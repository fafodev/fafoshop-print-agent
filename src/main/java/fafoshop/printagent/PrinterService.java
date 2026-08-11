package fafoshop.printagent;

import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.print.PageFormat;
import java.awt.print.Paper;
import java.awt.print.Printable;
import java.awt.print.PrinterException;
import java.awt.print.PrinterJob;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import javax.print.Doc;
import javax.print.DocFlavor;
import javax.print.DocPrintJob;
import javax.print.PrintException;
import javax.print.PrintService;
import javax.print.PrintServiceLookup;
import javax.print.SimpleDoc;
import javax.print.attribute.HashPrintRequestAttributeSet;
import javax.print.attribute.PrintRequestAttributeSet;
import javax.print.attribute.standard.PrinterResolution;

/**
 * Bọc {@code javax.print} (chuẩn JDK, module {@code java.desktop}) —
 * cross-platform thật (Windows dùng Print Spooler, macOS/Linux dùng CUPS
 * bên dưới cùng 1 API này). Xem docs/pos-in-hoa-don.md (gốc workspace).
 */
final class PrinterService {

	private final PrintStream log;

	PrinterService(PrintStream log) {
		this.log = log;
	}

	/** Liệt kê tên tất cả máy in đã cài trên máy này (theo đúng thứ tự OS trả về). */
	List<String> listPrinterNames() {
		List<String> names = new ArrayList<>();
		for (PrintService service : PrintServiceLookup.lookupPrintServices(null, null)) {
			names.add(service.getName());
		}
		return names;
	}

	/**
	 * In {@code content} (đã encode UTF-8) thẳng ra máy in tên
	 * {@code printerName}. Dùng {@link DocFlavor.BYTE_ARRAY#AUTOSENSE} —
	 * với hàng in cấu hình ở chế độ Raw/Generic (xem README), nội dung được
	 * chuyển thẳng tới thiết bị, không bị driver "dịch" lại.
	 *
	 * @throws PrinterNotFoundException nếu không tìm thấy máy in tên tương ứng
	 * @throws PrintException           nếu spooler/driver từ chối job in
	 */
	void print(String printerName, String content) throws PrinterNotFoundException, PrintException {
		PrintService target = findByName(printerName);
		if (target == null) {
			throw new PrinterNotFoundException(printerName);
		}

		byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
		Doc doc = new SimpleDoc(bytes, DocFlavor.BYTE_ARRAY.AUTOSENSE, null);
		DocPrintJob job = target.createPrintJob();

		log.println("[print-agent] In:Start printer=" + printerName + " bytes=" + bytes.length);
		job.print(doc, null);
		log.println("[print-agent] In:Success printer=" + printerName);
	}

	/**
	 * In 1 ảnh (PNG đã decode sẵn thành {@link BufferedImage}) — dùng cho bill
	 * thật (chữ + mã QR): frontend vẽ TOÀN BỘ bill lên canvas rồi gửi ảnh
	 * xuống đây, agent chỉ có nhiệm vụ "in y hệt ảnh nhận được", KHÔNG tự
	 * layout/font/encode lại gì cả — tránh mọi vấn đề bảng mã tiếng Việt trên
	 * máy in nhiệt (ESC/POS codepage) vì chữ đã được trình duyệt rasterize
	 * (vẽ thành điểm ảnh) sẵn từ trước.
	 *
	 * Dùng {@code java.awt.print.PrinterJob} (KHÁC {@code javax.print} ở
	 * {@link #print(String, String)}) vì cần vẽ (Graphics2D) chứ không chỉ
	 * gửi luồng byte thô — API chuẩn JDK, không phải dependency ngoài.
	 */
	/**
	 * DPI (điểm ảnh/inch) coi ảnh bill là được vẽ ở độ phân giải này — khớp độ
	 * phân giải chuẩn phổ biến của máy in nhiệt 58mm (203dpi, ~384 dot bề
	 * rộng in được ~48mm — xem comment CANVAS_WIDTH_PX trong
	 * fafoshop/src/app/pos/bill/bill-canvas-renderer.service.ts). Dùng con
	 * số này để tự dựng khổ giấy (Paper) đúng kích thước vật lý thay vì tin
	 * vào khổ giấy MẶC ĐỊNH của máy in đang chọn.
	 */
	private static final double PRINT_DPI = 203.0;

	void printImage(String printerName, BufferedImage image) throws PrinterNotFoundException, PrinterException {
		PrintService target = findByName(printerName);
		if (target == null) {
			throw new PrinterNotFoundException(printerName);
		}

		PrinterJob job = PrinterJob.getPrinterJob();
		job.setPrintService(target);

		// Tự dựng khổ giấy khớp CHÍNH XÁC kích thước ảnh ở PRINT_DPI, lề = 0 —
		// KHÔNG dùng job.defaultPage() (khổ giấy MẶC ĐỊNH của máy in đang
		// chọn, hoàn toàn không liên quan tới kích thước bill thật, gây co
		// giãn (scale) sai lệch khó lường tuỳ máy in — đã gặp thật lúc test:
		// bill bị thu nhỏ/mờ, cột số tiền bên phải bị đẩy ra ngoài vùng in).
		// job.validatePage() sau đó để driver chấp nhận khổ nếu hỗ trợ khổ
		// tuỳ chỉnh, hoặc trả về khổ gần nhất driver hỗ trợ nếu không.
		double widthPoints = image.getWidth() * 72.0 / PRINT_DPI;
		double heightPoints = image.getHeight() * 72.0 / PRINT_DPI;

		Paper paper = new Paper();
		paper.setSize(widthPoints, heightPoints);
		paper.setImageableArea(0, 0, widthPoints, heightPoints);

		PageFormat pageFormat = new PageFormat();
		pageFormat.setPaper(paper);
		pageFormat = job.validatePage(pageFormat);

		job.setPrintable(new ImagePrintable(image), pageFormat);

		// BẮT BUỘC yêu cầu rõ độ phân giải in cao nhất máy in hỗ trợ — không
		// gọi job.print() KHÔNG kèm attribute vì khi đó driver tự chọn chế độ
		// mặc định của NÓ (có thể là Draft/độ phân giải thấp gây mờ, không
		// nhất thiết là độ phân giải gốc của đầu in) — đã gặp thật lúc test
		// (chữ mờ, đứt nét dù ảnh gốc rất nét).
		PrintRequestAttributeSet attributes = new HashPrintRequestAttributeSet();
		PrinterResolution bestResolution = findBestResolution(target);
		if (bestResolution != null) {
			attributes.add(bestResolution);
		}

		String resolutionLog = bestResolution == null
				? "mac_dinh_driver"
				: bestResolution.getCrossFeedResolution(PrinterResolution.DPI) + "x"
						+ bestResolution.getFeedResolution(PrinterResolution.DPI) + "dpi";
		log.println("[print-agent] In:Start printer=" + printerName + " image=" + image.getWidth() + "x" + image.getHeight()
				+ " paperPt=" + Math.round(pageFormat.getWidth()) + "x" + Math.round(pageFormat.getHeight())
				+ " resolution=" + resolutionLog);
		job.print(attributes);
		log.println("[print-agent] In:Success printer=" + printerName);
	}

	/** Độ phân giải in CAO NHẤT máy in khai báo hỗ trợ (vd 305x305dpi với SATO_BRCVN_01) — null nếu máy in không khai báo. */
	private PrinterResolution findBestResolution(PrintService target) {
		Object supported = target.getSupportedAttributeValues(PrinterResolution.class, null, null);
		if (!(supported instanceof PrinterResolution[])) {
			log.println("[print-agent] Resolution:NoneReported (may in khong khai bao PrinterResolution qua javax.print)");
			return null;
		}

		PrinterResolution[] resolutions = (PrinterResolution[]) supported;
		PrinterResolution best = null;
		int bestDpi = -1;
		for (PrinterResolution r : resolutions) {
			int dpi = r.getCrossFeedResolution(PrinterResolution.DPI);
			log.println("[print-agent] Resolution:Option " + dpi + "x" + r.getFeedResolution(PrinterResolution.DPI) + "dpi");
			if (dpi > bestDpi) {
				bestDpi = dpi;
				best = r;
			}
		}
		return best;
	}

	/**
	 * Vẽ {@code image} lên trang, scale vừa khít vùng in thật SAU KHI driver
	 * validate khổ giấy (có thể khác khổ tự dựng ở printImage() nếu máy in
	 * không hỗ trợ khổ tuỳ chỉnh) — giữ đúng tỉ lệ ảnh gốc, canh giữa.
	 */
	private static final class ImagePrintable implements Printable {

		private final BufferedImage image;

		ImagePrintable(BufferedImage image) {
			this.image = image;
		}

		@Override
		public int print(Graphics graphics, PageFormat pageFormat, int pageIndex) {
			if (pageIndex > 0) {
				return NO_SUCH_PAGE;
			}

			Graphics2D g2d = (Graphics2D) graphics;
			g2d.translate(pageFormat.getImageableX(), pageFormat.getImageableY());

			double scaleX = pageFormat.getImageableWidth() / image.getWidth();
			double scaleY = pageFormat.getImageableHeight() / image.getHeight();
			double scale = Math.min(scaleX, scaleY);
			int drawWidth = (int) Math.round(image.getWidth() * scale);
			int drawHeight = (int) Math.round(image.getHeight() * scale);
			int offsetX = (int) Math.round((pageFormat.getImageableWidth() - drawWidth) / 2);
			g2d.drawImage(image, offsetX, 0, drawWidth, drawHeight, null);

			return PAGE_EXISTS;
		}
	}

	private PrintService findByName(String printerName) {
		for (PrintService service : PrintServiceLookup.lookupPrintServices(null, null)) {
			if (service.getName().equals(printerName)) {
				return service;
			}
		}
		return null;
	}

	static final class PrinterNotFoundException extends Exception {
		PrinterNotFoundException(String printerName) {
			super("Không tìm thấy máy in tên \"" + printerName + "\" trên máy này.");
		}
	}
}
