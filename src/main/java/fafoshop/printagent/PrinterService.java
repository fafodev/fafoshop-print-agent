package fafoshop.printagent;

import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.print.PageFormat;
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
	void printImage(String printerName, BufferedImage image) throws PrinterNotFoundException, PrinterException {
		PrintService target = findByName(printerName);
		if (target == null) {
			throw new PrinterNotFoundException(printerName);
		}

		PrinterJob job = PrinterJob.getPrinterJob();
		job.setPrintService(target);

		PageFormat pageFormat = job.defaultPage();
		job.setPrintable(new ImagePrintable(image), pageFormat);

		log.println("[print-agent] In:Start printer=" + printerName + " image=" + image.getWidth() + "x" + image.getHeight());
		job.print();
		log.println("[print-agent] In:Success printer=" + printerName);
	}

	/** Vẽ {@code image} lên trang, scale vừa khít bề rộng vùng in, giữ tỉ lệ, neo góc trên-trái. */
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

			double scale = pageFormat.getImageableWidth() / image.getWidth();
			int drawWidth = (int) Math.round(image.getWidth() * scale);
			int drawHeight = (int) Math.round(image.getHeight() * scale);
			g2d.drawImage(image, 0, 0, drawWidth, drawHeight, null);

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
