package fafoshop.printagent;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;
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
	 * === LỊCH SỬ QUAN TRỌNG — xem docs/pos-in-hoa-don.md mục 10 để biết đầy
	 * đủ diễn giải, ĐỪNG tự ý đổi lại theo trực giác mà không có log/ảnh in
	 * thật kiểm chứng ===
	 *
	 * Bản trước dùng {@code java.awt.print.PrinterJob} + {@code Printable}
	 * (vẽ tay qua {@code Graphics2D}, tự tính {@code PageFormat}/{@code Paper}
	 * khớp đúng kích thước ảnh). Với Xprinter XP-365B (driver Seagull), cách
	 * đó gặp lỗi RẤT khó chẩn đoán: đã xác nhận bằng log ngay trong callback
	 * {@code Printable.print()} rằng driver GỌI LẠI callback NHIỀU LẦN (quan
	 * sát được 3 lần) cho cùng 1 lần in, mỗi lần đều nhận ĐÚNG giá trị
	 * {@code PageFormat} mình đã set (không hề bị "âm thầm đổi" như các lần
	 * nghi ngờ trước) — nhưng kết quả in ra vẫn SAI (lệch trái, mất chữ đầu
	 * dòng), nghi driver tự chia ảnh thành nhiều "dải" (band) và ghép chúng
	 * không khớp trên giấy vật lý. Đây là lỗi nằm SÂU trong cách driver xử
	 * lý API {@code java.awt.print}, không sửa được từ phía code gọi.
	 *
	 * Nên đã CHUYỂN HẲN sang {@code javax.print} (giống hệt {@link #print}
	 * ở trên, dùng chung 1 API), gửi thẳng ảnh dưới dạng PNG bytes qua
	 * {@link DocFlavor.BYTE_ARRAY#PNG} — để driver/spooler tự lo việc
	 * rasterize/scale/đặt trang, KHÔNG qua {@code Graphics2D}/
	 * {@code PageFormat} do code tự quản lý nữa. Đã xác nhận
	 * {@code target.getSupportedDocFlavors()} có {@code image/png} trước khi
	 * đổi. Nếu driver không tự scale-to-fit đúng ý (vd không full khổ, có
	 * khoảng trắng thừa) thì bước tiếp theo là thử thêm
	 * {@code MediaPrintableArea}/{@code MediaSize} vào
	 * {@code PrintRequestAttributeSet} bên dưới để hint kích thước, KHÔNG
	 * quay lại {@code Graphics2D} (đã chứng minh không đáng tin với driver
	 * này).
	 */
	void printImage(String printerName, BufferedImage rawImage) throws PrinterNotFoundException, PrintException {
		PrintService target = findByName(printerName);
		if (target == null) {
			throw new PrinterNotFoundException(printerName);
		}

		// Đã thử PAD ảnh thêm khoảng trắng bên phải (+ markCorners chặn
		// auto-crop) để dịch nội dung sang trái — KHÔNG có tác dụng dịch vị
		// trí, chỉ làm content co nhỏ lại (giữ nguyên điểm bắt đầu). Kết
		// luận: driver luôn neo điểm x=0 của ẢNH NGUỒN vào đúng x=marginMm
		// của MediaPrintableArea khi scale-to-fit, bất kể ảnh có padding hay
		// không — muốn dịch vị trí bắt đầu, phải đổi CHÍNH marginMm (x) chứ
		// không phải nội dung ảnh (xem docs mục 10, case XP-365B).
		//
		// markCorners() (4 pixel đen ở góc, chặn driver auto-crop viền
		// trắng) không còn cần thiết nữa: từ khi startXMm/imageableWidthMm
		// được ĐẶT CỐ ĐỊNH theo số đo thực tế (không suy ra tự động theo
		// bounding box nội dung), auto-crop không còn ảnh hưởng gì tới kết
		// quả cuối. Bỏ hẳn markCorners — 4 pixel đó tạo vệt/đường kẻ nhìn
		// thấy được gần mép giấy khi in ra thật.
		BufferedImage image = rawImage;

		byte[] pngBytes;
		try {
			ByteArrayOutputStream buffer = new ByteArrayOutputStream();
			ImageIO.write(image, "png", buffer);
			pngBytes = buffer.toByteArray();
		} catch (IOException e) {
			throw new PrintException("Không encode được ảnh PNG để gửi in: " + e.getMessage());
		}

		Doc doc = new SimpleDoc(pngBytes, DocFlavor.BYTE_ARRAY.PNG, null);
		DocPrintJob job = target.createPrintJob();

		// BẮT BUỘC yêu cầu rõ độ phân giải in cao nhất máy in hỗ trợ — không
		// gửi job KHÔNG kèm attribute vì khi đó driver tự chọn chế độ mặc
		// định của NÓ (có thể là Draft/độ phân giải thấp gây mờ, không nhất
		// thiết là độ phân giải gốc của đầu in) — đã gặp thật lúc test (chữ
		// mờ, đứt nét dù ảnh gốc rất nét).
		PrintRequestAttributeSet attributes = new HashPrintRequestAttributeSet();
		PrinterResolution bestResolution = findBestResolution(target);
		if (bestResolution != null) {
			attributes.add(bestResolution);
		}

		// BẮT BUỘC chỉ rõ MediaPrintableArea (vùng in mong muốn, mm) — đã thử
		// gửi PNG KHÔNG kèm attribute này: driver dùng margin mặc định kiểu
		// tài liệu văn phòng (rất lớn so với khổ giấy hẹp), co ảnh xuống còn
		// vài mm, gần như không đọc được (xem docs mục 10, case XP-365B).
		// Giữ nguyên Media mặc định (khổ giấy driver đã biết, khớp Stock đã
		// cấu hình) nhưng tự tính lại MediaPrintableArea khớp đúng tỉ lệ ảnh
		// — cùng công thức margin đã đo ổn định (xem
		// javax.awt.print.PrinterJob-based version cũ trong lịch sử git):
		// lề trái/trên/dưới ~1.27mm, lề phải rộng hơn ~2.5mm (chừa an toàn
		// cho cột số tiền canh phải, tránh tràn mép giấy thật hẹp hơn khổ
		// driver báo cáo).
		javax.print.attribute.standard.Media defaultMedia = (javax.print.attribute.standard.Media) target
				.getDefaultAttributeValue(javax.print.attribute.standard.Media.class);
		if (defaultMedia instanceof javax.print.attribute.standard.MediaSizeName) {
			javax.print.attribute.standard.MediaSize mediaSize = javax.print.attribute.standard.MediaSize
					.getMediaSizeForName((javax.print.attribute.standard.MediaSizeName) defaultMedia);
			if (mediaSize != null) {
				float mediaWidthMm = mediaSize.getX(javax.print.attribute.Size2DSyntax.MM);
				// TÁCH RIÊNG x (điểm bắt đầu, thử nhỏ hơn để dịch trái) khỏi
				// width (giữ CỐ ĐỊNH 55.23mm — mức "độ rộng chữ đẹp" đã xác
				// nhận, không muốn đổi cỡ chữ). Đã thử pad ảnh (không tác
				// dụng, xem lịch sử) — giờ thử lại chính x của
				// MediaPrintableArea với markCorners đang chặn auto-crop
				// (lần thử x trước đó KHÔNG có markCorners, có thể đã bị
				// auto-crop làm hỏng phép thử — xem docs mục 10, case
				// XP-365B).
				float topMarginMm = 0.77f;
				float startXMm = 3.1f; // dịch phải thêm 1mm nữa so với 2.1mm trước đó
				float imageableWidthMm = 53.23f; // giảm full 2mm (từ 55.23) theo yêu cầu thực tế
				float scaleMmPerPx = imageableWidthMm / image.getWidth();
				float imageableHeightMm = image.getHeight() * scaleMmPerPx;

				attributes.add(defaultMedia);
				attributes.add(new javax.print.attribute.standard.MediaPrintableArea(
						startXMm, topMarginMm, imageableWidthMm, imageableHeightMm,
						javax.print.attribute.Size2DSyntax.MM));
				log.println("[print-agent] MediaPrintableArea mediaWidthMm=" + mediaWidthMm
						+ " startXMm=" + startXMm + " imageableWidthMm=" + imageableWidthMm + " imageableHeightMm=" + imageableHeightMm);
			} else {
				log.println("[print-agent] Canh_bao:KhongLayDuocMediaSize (in theo mac dinh driver, co the sai khong)");
			}
		} else {
			log.println("[print-agent] Canh_bao:KhongCoDefaultMediaSizeName (in theo mac dinh driver, co the sai khong)");
		}

		String resolutionLog = bestResolution == null
				? "mac_dinh_driver"
				: bestResolution.getCrossFeedResolution(PrinterResolution.DPI) + "x"
						+ bestResolution.getFeedResolution(PrinterResolution.DPI) + "dpi";
		log.println("[print-agent] In:Start(PNG) printer=" + printerName + " image=" + image.getWidth() + "x" + image.getHeight()
				+ " bytes=" + pngBytes.length + " resolution=" + resolutionLog);
		job.print(doc, attributes);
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
	 * Mở rộng canvas ảnh thêm {@code extraPx} cột trắng bên PHẢI, vẽ nguyên
	 * ảnh gốc sát trái — dùng để dịch nội dung sang trái khi in (xem comment
	 * ở {@link #printImage}). PHẢI gọi {@link #markCorners} sau bước này để
	 * phần trắng vừa thêm không bị driver auto-crop mất.
	 */
	private static BufferedImage padRight(BufferedImage source, int extraPx) {
		BufferedImage padded = new BufferedImage(source.getWidth() + extraPx, source.getHeight(), BufferedImage.TYPE_INT_RGB);
		java.awt.Graphics2D g2d = padded.createGraphics();
		g2d.setColor(java.awt.Color.WHITE);
		g2d.fillRect(0, 0, padded.getWidth(), padded.getHeight());
		g2d.drawImage(source, 0, 0, null);
		g2d.dispose();
		return padded;
	}

	/**
	 * Đánh dấu 4 góc ảnh bằng 1 pixel đen (gần như không nhìn thấy khi in
	 * trên nền trắng) — chống driver tự "cắt viền trắng" (auto-crop) trước
	 * khi tính tỉ lệ in, khiến bounding box luôn tính đúng FULL kích thước
	 * ảnh gốc thay vì chỉ vùng có chữ (xem comment ở {@link #printImage}).
	 */
	private static BufferedImage markCorners(BufferedImage source) {
		BufferedImage marked = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_RGB);
		java.awt.Graphics2D g2d = marked.createGraphics();
		g2d.drawImage(source, 0, 0, null);
		g2d.dispose();

		int w = marked.getWidth();
		int h = marked.getHeight();
		int black = java.awt.Color.BLACK.getRGB();
		marked.setRGB(0, 0, black);
		marked.setRGB(w - 1, 0, black);
		marked.setRGB(0, h - 1, black);
		marked.setRGB(w - 1, h - 1, black);
		return marked;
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
