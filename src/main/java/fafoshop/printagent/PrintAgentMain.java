package fafoshop.printagent;

import java.awt.image.BufferedImage;
import java.awt.print.PrinterException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;

import javax.imageio.ImageIO;
import javax.print.PrintException;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

/**
 * Entry point local print agent — HTTP server thuần JDK, chỉ bind
 * {@code 127.0.0.1} (không mở ra mạng ngoài), nhận lệnh in từ frontend
 * Angular (POS) và in thẳng qua {@link PrinterService}, không qua popup
 * trình duyệt.
 *
 * Endpoint:
 * <ul>
 *   <li>{@code GET /health} — kiểm tra agent đang chạy.</li>
 *   <li>{@code GET /printers} — liệt kê tên máy in cài trên máy.</li>
 *   <li>{@code POST /print} — body {@code {"printerName":"...","content":"..."}}, in ngay.</li>
 * </ul>
 *
 * Xem đầy đủ thiết kế tại {@code ../docs/pos-in-hoa-don.md} (gốc workspace).
 */
public final class PrintAgentMain {

	private static final String VERSION = "0.1.0";

	public static void main(String[] args) throws IOException {
		AgentConfig config = AgentConfig.load();
		PrinterService printerService = new PrinterService(System.out);
		CorsSupport cors = new CorsSupport(config.allowedOrigins);

		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", config.port), 0);
		server.setExecutor(Executors.newFixedThreadPool(4));

		server.createContext("/health", corsWrapped(cors, PrintAgentMain::handleHealth));
		server.createContext("/printers", corsWrapped(cors, exchange -> handlePrinters(exchange, printerService)));
		server.createContext("/print", corsWrapped(cors, exchange -> handlePrint(exchange, printerService, config)));

		server.start();

		if (config.debugSaveLastPrint) {
			System.out.println("[print-agent] Config:DebugSaveLastPrint bật — mỗi ảnh in sẽ được lưu đè vào "
					+ "agent-last-print.png để kiểm tra, KHÔNG dùng cờ này ở môi trường thật (lưu lại nội dung hoá đơn khách).");
		}

		System.out.println("[print-agent] Start:Listening http://127.0.0.1:" + config.port
				+ " version=" + VERSION + " allowedOrigins=" + config.allowedOrigins);
	}

	/** Bọc mọi handler: xử lý preflight OPTIONS + áp header CORS trước khi vào logic thật. */
	private static HttpHandler corsWrapped(CorsSupport cors, HttpHandler inner) {
		return exchange -> {
			boolean allowed = cors.applyHeaders(exchange);

			if (CorsSupport.isPreflight(exchange)) {
				exchange.sendResponseHeaders(allowed ? 204 : 403, -1);
				exchange.close();
				return;
			}

			if (!allowed) {
				writeJson(exchange, 403, new Json.ObjectBuilder()
						.putBoolean("ok", false)
						.putString("error", "Origin không được phép gọi print agent.")
						.build());
				return;
			}

			try {
				inner.handle(exchange);
			} catch (Exception e) {
				System.out.println("[print-agent] Handler:Error " + e);
				writeJson(exchange, 500, new Json.ObjectBuilder()
						.putBoolean("ok", false)
						.putString("error", "Lỗi nội bộ agent: " + e.getMessage())
						.build());
			}
		};
	}

	private static void handleHealth(HttpExchange exchange) throws IOException {
		writeJson(exchange, 200, new Json.ObjectBuilder()
				.putBoolean("ok", true)
				.putString("version", VERSION)
				.build());
	}

	private static void handlePrinters(HttpExchange exchange, PrinterService printerService) throws IOException {
		if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
			writeJson(exchange, 405, new Json.ObjectBuilder().putBoolean("ok", false)
					.putString("error", "Chỉ hỗ trợ GET.").build());
			return;
		}
		List<String> names = printerService.listPrinterNames();
		writeJson(exchange, 200, new Json.ObjectBuilder()
				.putBoolean("ok", true)
				.putStringArray("printers", names)
				.build());
	}

	/**
	 * Nhận 1 trong 2 hình dạng body:
	 * <ul>
	 *   <li>{@code {"printerName":"...","imageBase64":"..."}} — ẢNH PNG (bill
	 *   thật, chữ + QR đã được frontend vẽ sẵn lên canvas) — đường chính dùng
	 *   cho in hoá đơn, tránh mọi vấn đề bảng mã tiếng Việt trên máy in nhiệt
	 *   vì chữ đã rasterize (vẽ thành điểm ảnh) từ trình duyệt.</li>
	 *   <li>{@code {"printerName":"...","content":"..."}} — TEXT thuần, dùng
	 *   để test nhanh (curl) hoặc in nội dung không cần layout đặc biệt.</li>
	 * </ul>
	 * Có cả 2 field thì ưu tiên {@code imageBase64}.
	 */
	private static void handlePrint(HttpExchange exchange, PrinterService printerService, AgentConfig config) throws IOException {
		if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
			writeJson(exchange, 405, new Json.ObjectBuilder().putBoolean("ok", false)
					.putString("error", "Chỉ hỗ trợ POST.").build());
			return;
		}

		String body = readBody(exchange);
		Map<String, String> fields = Json.parseFlatObject(body);
		String printerName = fields.get("printerName");
		String imageBase64 = fields.get("imageBase64");
		String content = fields.get("content");

		if (printerName == null || printerName.trim().isEmpty()) {
			writeJson(exchange, 400, new Json.ObjectBuilder().putBoolean("ok", false)
					.putString("error", "Thiếu printerName.").build());
			return;
		}
		if ((imageBase64 == null || imageBase64.trim().isEmpty())
				&& (content == null || content.isEmpty())) {
			writeJson(exchange, 400, new Json.ObjectBuilder().putBoolean("ok", false)
					.putString("error", "Thiếu imageBase64 hoặc content.").build());
			return;
		}

		try {
			if (imageBase64 != null && !imageBase64.trim().isEmpty()) {
				BufferedImage image = decodeImage(imageBase64);
				if (config.debugSaveLastPrint) {
					saveDebugImage(image);
				}
				printerService.printImage(printerName, image);
			} else {
				printerService.print(printerName, content);
			}
			writeJson(exchange, 200, new Json.ObjectBuilder().putBoolean("ok", true).build());
		} catch (PrinterService.PrinterNotFoundException e) {
			writeJson(exchange, 404, new Json.ObjectBuilder().putBoolean("ok", false)
					.putString("error", e.getMessage()).build());
		} catch (PrintException | PrinterException e) {
			writeJson(exchange, 502, new Json.ObjectBuilder().putBoolean("ok", false)
					.putString("error", "Máy in từ chối lệnh in: " + e.getMessage()).build());
		} catch (IllegalArgumentException e) {
			writeJson(exchange, 400, new Json.ObjectBuilder().putBoolean("ok", false)
					.putString("error", "imageBase64 không hợp lệ: " + e.getMessage()).build());
		}
	}

	/**
	 * Lưu đè ảnh vừa nhận vào {@code agent-last-print.png} (cùng thư mục chạy
	 * agent) khi {@code debugSaveLastPrint=true} trong {@code agent.properties}
	 * — dùng để kiểm tra ảnh THỰC SỰ gửi cho agent có đúng không mà không cần
	 * phụ thuộc chất lượng/khổ giấy máy in vật lý (tách bạch lỗi ở tầng render
	 * FE khỏi lỗi ở tầng in vật lý). Best-effort — lỗi ghi file không được
	 * làm hỏng luồng in chính.
	 */
	private static void saveDebugImage(BufferedImage image) {
		try {
			Path path = Path.of("agent-last-print.png");
			ImageIO.write(image, "png", path.toFile());
			System.out.println("[print-agent] Debug:SavedLastPrint " + path.toAbsolutePath());
		} catch (IOException e) {
			System.out.println("[print-agent] Debug:SaveFailed " + e);
		}
	}

	private static BufferedImage decodeImage(String imageBase64) throws IOException {
		// Chấp nhận cả chuỗi thô lẫn dạng data URL "data:image/png;base64,...".
		String base64 = imageBase64;
		int commaIndex = base64.indexOf(',');
		if (base64.startsWith("data:") && commaIndex >= 0) {
			base64 = base64.substring(commaIndex + 1);
		}
		byte[] bytes = Base64.getDecoder().decode(base64);
		BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
		if (image == null) {
			throw new IllegalArgumentException("không đọc được dữ liệu ảnh (không phải PNG/JPEG hợp lệ).");
		}
		return image;
	}

	private static String readBody(HttpExchange exchange) throws IOException {
		try (InputStream is = exchange.getRequestBody()) {
			return new String(is.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	private static void writeJson(HttpExchange exchange, int statusCode, String json) throws IOException {
		byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
		exchange.sendResponseHeaders(statusCode, bytes.length);
		try (var os = exchange.getResponseBody()) {
			os.write(bytes);
		}
	}

	/**
	 * Cấu hình agent — đọc từ {@code agent.properties} nằm CÙNG thư mục với
	 * file jar đang chạy (nếu có), fallback về mặc định nếu không có file
	 * hoặc thiếu key. Cho phép đổi domain frontend production sau này mà
	 * KHÔNG cần build lại agent.
	 */
	static final class AgentConfig {

		final int port;
		final List<String> allowedOrigins;
		final boolean debugSaveLastPrint;

		private AgentConfig(int port, List<String> allowedOrigins, boolean debugSaveLastPrint) {
			this.port = port;
			this.allowedOrigins = allowedOrigins;
			this.debugSaveLastPrint = debugSaveLastPrint;
		}

		static AgentConfig load() {
			int port = 9199;
			List<String> origins = new ArrayList<>(Arrays.asList("http://localhost:4200"));
			boolean debugSaveLastPrint = false;

			Path configPath = findConfigPath();
			if (configPath != null && Files.exists(configPath)) {
				try (InputStream is = Files.newInputStream(configPath)) {
					Properties props = new Properties();
					props.load(is);
					if (props.containsKey("port")) {
						port = Integer.parseInt(props.getProperty("port").trim());
					}
					if (props.containsKey("allowedOrigins")) {
						origins = new ArrayList<>();
						for (String origin : props.getProperty("allowedOrigins").split(",")) {
							if (!origin.trim().isEmpty()) {
								origins.add(origin.trim());
							}
						}
					}
					if (props.containsKey("debugSaveLastPrint")) {
						debugSaveLastPrint = Boolean.parseBoolean(props.getProperty("debugSaveLastPrint").trim());
					}
					System.out.println("[print-agent] Config:Loaded " + configPath);
				} catch (IOException | NumberFormatException e) {
					System.out.println("[print-agent] Config:LoadFailed " + e + " — dùng mặc định.");
				}
			} else {
				System.out.println("[print-agent] Config:UsingDefault (không thấy agent.properties)");
			}

			return new AgentConfig(port, origins, debugSaveLastPrint);
		}

		private static Path findConfigPath() {
			try {
				Path jarDir = Path.of(PrintAgentMain.class.getProtectionDomain()
						.getCodeSource().getLocation().toURI()).getParent();
				return jarDir == null ? null : jarDir.resolve("agent.properties");
			} catch (Exception e) {
				return null;
			}
		}
	}
}
