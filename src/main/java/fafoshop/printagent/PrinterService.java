package fafoshop.printagent;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.print.PageFormat;
import java.awt.print.Printable;
import java.awt.print.PrinterException;
import java.awt.print.PrinterJob;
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
		// Số đo TAY, hardcode riêng cho khổ giấy hoá đơn 56mm liên tục
		// (Stock "Long label" đã cấu hình trên queue in bill) — xem lịch sử
		// đo đạc đầy đủ ở docs/pos-in-hoa-don.md mục 10, case XP-365B. KHÔNG
		// tái dùng số này cho khổ giấy khác (vd nhãn sản phẩm, xem
		// {@link #printImageWithWidthMm}) — mỗi khổ giấy vật lý khác nhau
		// PHẢI đo lại từ đầu theo đúng quy trình ở đó, không copy số liệu.
		//
		// Đã thử PAD ảnh thêm khoảng trắng bên phải (+ markCorners chặn
		// auto-crop) để dịch nội dung sang trái — KHÔNG có tác dụng dịch vị
		// trí, chỉ làm content co nhỏ lại (giữ nguyên điểm bắt đầu). Kết
		// luận: driver luôn neo điểm x=0 của ẢNH NGUỒN vào đúng x=marginMm
		// của MediaPrintableArea khi scale-to-fit, bất kể ảnh có padding hay
		// không — muốn dịch vị trí bắt đầu, phải đổi CHÍNH marginMm (x) chứ
		// không phải nội dung ảnh (xem docs mục 10, case XP-365B).
		printImage(printerName, rawImage, new PrintableAreaMm(3.1f, 0.77f, 53.23f), false, true, true);
	}

	/**
	 * In ảnh với vùng in bề rộng = {@code widthMm}, lệch trái/trên =
	 * {@code startXMm}/{@code topMarginMm} — TẤT CẢ truyền THẲNG TỪ FRONTEND
	 * ("Cấu hình in nhãn": khổ nhãn tự đo + 2 ô lệch trái/trên để canh chỉnh
	 * tay, mặc định 0) — dùng cho in NHÃN sản phẩm. KHÁC hẳn
	 * {@link #printImage(String, BufferedImage)} (đường bill, số đo hardcode
	 * riêng cho khổ 56mm liên tục).
	 *
	 * <p><b>LỊCH SỬ QUAN TRỌNG</b> (xem docs/pos-in-nhan-san-pham.md, gốc
	 * workspace):</p>
	 * <ol>
	 *   <li>Bản ĐẦU TIÊN KHÔNG nhận {@code widthMm}, tự tính full-bleed từ
	 *   {@code target.getDefaultAttributeValue(Media.class)} (tin thẳng khổ
	 *   giấy mặc định driver báo cáo). Test thật với queue nhãn
	 *   `X365_Label_print` (Stock "Die-Cut Labels" 50x30mm, gap 3mm) phát
	 *   hiện: {@code javax.print} báo SAI khổ (78.7mm thay vì 50mm) dù ĐÃ
	 *   XÁC MINH BẰNG CÔNG CỤ NGOÀI JDK (PowerShell
	 *   {@code Get-PrintConfiguration}, đọc thẳng PrintTicket XML của
	 *   Windows) rằng driver/Windows biết ĐÚNG 50x30mm — lỗi nằm ở cầu nối
	 *   GDI cũ mà {@code javax.print} dùng để đọc {@code MediaSizeName} của
	 *   Stock die-cut custom, KHÔNG phải lỗi driver/cấu hình (khác Stock
	 *   liên tục "Long label" của bill, cái đó Java đọc đúng). → Đổi sang
	 *   nhận {@code widthMm} tường minh từ FE, KHÔNG BAO GIỜ tin
	 *   {@code getDefaultAttributeValue(Media.class)} để TÍNH KÍCH THƯỚC với
	 *   Stock die-cut (chỉ dùng để CHỌN đúng Stock đang active).</li>
	 *   <li>Bản 2 hardcode x=0/top=0 (giả định driver tôn trọng "padding=0"
	 *   đã set thủ công trên Windows) — test thật: khung vẫn đúng kích thước
	 *   50x30mm nhưng bị ĐẨY NGUYÊN KHỐI sang phải/xuống (đo tay ~4mm/~1mm),
	 *   giống HỆT hiện tượng đã gặp với bill (mục 10 `pos-in-hoa-don.md`) dù
	 *   Stock khác hẳn — driver/đầu in có lề cơ khí thật không tôn trọng
	 *   x=0/top=0 dù request đúng. → Đổi sang nhận LUÔN {@code startXMm}/
	 *   {@code topMarginMm} từ FE (thay vì hardcode 0), để canh chỉnh qua UI
	 *   (đổi số → in thử → đo → chỉnh lại) KHÔNG cần build lại agent mỗi lần —
	 *   đúng quy trình lặp đã dùng để tune bill (mục 10.7-10.9), chỉ khác chỗ
	 *   giờ số này nằm ở FE thay vì hardcode Java vì còn đang trong giai đoạn
	 *   dò số đúng.</li>
	 * </ol>
	 */
	void printImageWithWidthMm(String printerName, BufferedImage rawImage, float widthMm, float startXMm, float topMarginMm)
			throws PrinterNotFoundException, PrintException {
		// dùng markCorners=true — xem giải thích đầy đủ ở tham số cùng tên
		// trong printImage() bên dưới. TÓM TẮT: queue nhãn còn đang trong
		// giai đoạn DÒ SỐ startX/topMargin đúng, PHẢI loại trừ khả năng
		// driver auto-crop viền trắng làm sai lệch phép đo TRƯỚC khi kết
		// luận bất kỳ điều gì về "lề cơ khí" — đúng quy trình mục 10.9
		// `pos-in-hoa-don.md`, bài học đã bị bỏ sót ở bản trước của method
		// này (kết luận vội "lề cơ khí tối thiểu" mà chưa loại trừ auto-crop).
		printImage(printerName, rawImage, new PrintableAreaMm(startXMm, topMarginMm, widthMm), true, true, false);
	}

	/**
	 * ĐƯỜNG THỨ 2 cho in nhãn — dùng {@code java.awt.print.PrinterJob} +
	 * {@code Graphics2D.drawImage()} (vẽ tràn hết KHỔ GIẤY THẬT, giống hệt
	 * cách {@code System.Drawing.Printing.PrintDocument} bên .NET vẽ đầy
	 * {@code e.PageBounds}) THAY VÌ đưa PNG thô cho driver tự giải mã/đặt vị
	 * trí qua {@code javax.print} + {@code DocFlavor.BYTE_ARRAY.PNG}
	 * ({@link #printImageWithWidthMm}).
	 *
	 * <p><b>Vì sao thử đường này</b>: test thật xác nhận (xem
	 * docs/pos-in-nhan-san-pham.md) — CÙNG ảnh, CÙNG máy `X365_Label_print`,
	 * in qua {@code javax.print}+PNG DocFlavor → lệch phải/xuống ~4mm/~1mm;
	 * in qua .NET {@code PrintDocument} (vẽ Graphics trực tiếp, hoàn toàn
	 * ngoài JDK) → gần đúng, chỉ lệch rất nhẹ. Đã loại trừ auto-crop
	 * (markCorners không đổi kết quả) và loại trừ việc add attribute
	 * {@code Media} (bỏ đi cũng không đổi kết quả) — tức lỗi nằm ở CHÍNH
	 * cách {@code javax.print}+PNG DocFlavor giao ảnh cho driver xử lý, khác
	 * hẳn cách GDI vẽ trực tiếp (.NET) hay AWT vẽ trực tiếp (method này).</p>
	 *
	 * <p><b>Khác gì với bản {@code java.awt.print.PrinterJob} ĐÃ BỎ của
	 * bill</b> (mục 10, docs/pos-in-hoa-don.md — driver gọi lại callback 3
	 * lần, PageFormat "mồ côi" bị bỏ qua âm thầm, ảnh bị chia dải lệch)?
	 * Khác 2 điểm cố ý tránh lặp lại lỗi cũ:</p>
	 * <ol>
	 *   <li>KHÔNG tự dựng {@code Paper}/{@code PageFormat} mới rồi gán lại —
	 *   dùng NGUYÊN {@code job.defaultPage()} (bản gốc driver trả về, không
	 *   "mồ côi"), chỉ ĐỌC kích thước từ đó, không sửa.</li>
	 *   <li>Vẽ tràn {@code pageFormat.getWidth()/getHeight()} (kích thước
	 *   TOÀN TRANG, đơn vị point) sau khi dịch ngược {@code Graphics2D} về
	 *   đúng gốc (0,0) vật lý — giống hệt {@code e.PageBounds} bên .NET,
	 *   KHÔNG dùng imageable area (vùng driver tự trừ lề) như cách thường
	 *   dùng cho tài liệu văn phòng.</li>
	 * </ol>
	 * Nếu vẫn gặp lại lỗi banding/callback nhiều lần như bill, PHẢI quay lại
	 * {@link #printImageWithWidthMm} và tìm hướng khác — KHÔNG cố sửa tiếp
	 * đường {@code java.awt.print} này thêm lần nữa (bill đã tốn nhiều công
	 * theo hướng đó rồi mới bỏ).
	 */
	void printImageViaGraphics(String printerName, BufferedImage image) throws PrinterNotFoundException, PrintException {
		PrintService target = findByName(printerName);
		if (target == null) {
			throw new PrinterNotFoundException(printerName);
		}

		PrinterJob job = PrinterJob.getPrinterJob();
		try {
			job.setPrintService(target);
		} catch (PrinterException e) {
			throw new PrintException("Không gán được job cho máy in: " + e.getMessage());
		}

		PageFormat pageFormat = job.defaultPage();
		log.println("[print-agent] AwtPageFormat widthPt=" + pageFormat.getWidth() + " heightPt=" + pageFormat.getHeight()
				+ " imageableX=" + pageFormat.getImageableX() + " imageableY=" + pageFormat.getImageableY()
				+ " imageableWidthPt=" + pageFormat.getImageableWidth() + " imageableHeightPt=" + pageFormat.getImageableHeight());

		job.setPrintable((graphics, format, pageIndex) -> {
			if (pageIndex > 0) {
				return Printable.NO_SUCH_PAGE;
			}
			Graphics2D g2d = (Graphics2D) graphics;
			// Graphics2D mặc định đã dịch gốc toạ độ (0,0) sang điểm bắt đầu
			// vùng imageable (SAU khi trừ lề driver tự áp) — dịch ngược lại
			// để vẽ tràn hết TOÀN BỘ trang tính từ mép giấy thật, giống hệt
			// e.PageBounds bên .NET (không phải e.MarginBounds).
			g2d.translate(-format.getImageableX(), -format.getImageableY());
			g2d.drawImage(image, 0, 0, (int) Math.round(format.getWidth()), (int) Math.round(format.getHeight()), null);
			return Printable.PAGE_EXISTS;
		}, pageFormat);

		try {
			log.println("[print-agent] In:Start(AWT) printer=" + printerName + " image=" + image.getWidth() + "x" + image.getHeight());
			job.print();
			log.println("[print-agent] In:Success(AWT) printer=" + printerName);
		} catch (PrinterException e) {
			throw new PrintException("Máy in từ chối lệnh in (AWT): " + e.getMessage());
		}
	}

	/**
	 * ĐƯỜNG THỨ 3 cho in nhãn — kết hợp ưu điểm 2 đường trên: gửi qua
	 * {@code javax.print} với {@code DocFlavor.SERVICE_FORMATTED.PRINTABLE}
	 * (thay vì {@code BYTE_ARRAY.PNG}) kèm {@code MediaPrintableArea} — để
	 * PRINT SERVICE (không phải code mình) tự dựng {@code PageFormat} TỪ
	 * ĐÚNG attributes đã khai (đã xác nhận javax.print đọc/tính kích thước
	 * đúng qua đường {@link #printImageWithWidthMm}), rồi mình chỉ vẽ ảnh
	 * qua {@code Graphics2D} lên format đó (giống .NET) — KHÔNG tự đọc
	 * {@code job.defaultPage()} (cách {@link #printImageViaGraphics} vừa
	 * thất bại nặng, vì nó bỏ qua toàn bộ attributes, dùng lề mặc định to
	 * hơn cả khổ giấy).
	 *
	 * <p>Nếu đường này VẪN lệch giống {@link #printImageWithWidthMm}
	 * (BYTE_ARRAY.PNG) → kết luận: lỗi nằm ở tầng SÂU HƠN (driver/spooler
	 * Windows xử lý sai bất kể qua DocFlavor nào của Java, kể cả khi Java
	 * tính đúng kích thước) — lúc đó chấp nhận ~4mm/~1mm là giới hạn thật
	 * KHÔNG sửa được từ code, quay lại hướng giảm khổ nội dung (đã chuẩn bị
	 * sẵn ở {@link #printImageWithWidthMm}, chỉ cần FE gửi width nhỏ hơn).
	 * Nếu đường này ĐÚNG như .NET → xác nhận lỗi nằm CỤ THỂ ở cách
	 * {@code BYTE_ARRAY.PNG} bị driver xử lý, chuyển hẳn nhãn sang dùng
	 * đường này.</p>
	 */
	void printImageViaServiceFormattedPrintable(
			String printerName, BufferedImage image, float widthMm, float startXMm, float topMarginMm)
			throws PrinterNotFoundException, PrintException {
		PrintService target = findByName(printerName);
		if (target == null) {
			throw new PrinterNotFoundException(printerName);
		}

		float scaleMmPerPx = widthMm / image.getWidth();
		float heightMm = image.getHeight() * scaleMmPerPx;

		PrintRequestAttributeSet attributes = new HashPrintRequestAttributeSet();
		javax.print.attribute.standard.Media defaultMedia = (javax.print.attribute.standard.Media) target
				.getDefaultAttributeValue(javax.print.attribute.standard.Media.class);
		if (defaultMedia != null) {
			attributes.add(defaultMedia);
		}
		attributes.add(new javax.print.attribute.standard.MediaPrintableArea(
				startXMm, topMarginMm, widthMm, heightMm, javax.print.attribute.Size2DSyntax.MM));

		Printable printable = (graphics, format, pageIndex) -> {
			if (pageIndex > 0) {
				return Printable.NO_SUCH_PAGE;
			}
			log.println("[print-agent] SfpPageFormat widthPt=" + format.getWidth() + " heightPt=" + format.getHeight()
					+ " imageableX=" + format.getImageableX() + " imageableY=" + format.getImageableY()
					+ " imageableWidthPt=" + format.getImageableWidth() + " imageableHeightPt=" + format.getImageableHeight());
			Graphics2D g2d = (Graphics2D) graphics;
			// KHÔNG tự dịch translate ở đây — nếu print service dựng đúng
			// PageFormat từ MediaPrintableArea đã khai, gốc (0,0) Graphics2D
			// PHẢI đã tương ứng ĐÚNG điểm (startXMm, topMarginMm) mình yêu
			// cầu, vẽ ngay tại (0,0) với đúng kích thước imageable.
			g2d.drawImage(image, 0, 0, (int) Math.round(format.getImageableWidth()), (int) Math.round(format.getImageableHeight()), null);
			return Printable.PAGE_EXISTS;
		};

		Doc doc = new SimpleDoc(printable, DocFlavor.SERVICE_FORMATTED.PRINTABLE, null);
		DocPrintJob job = target.createPrintJob();
		try {
			log.println("[print-agent] In:Start(SFP) printer=" + printerName + " image=" + image.getWidth() + "x" + image.getHeight()
					+ " widthMm=" + widthMm + " heightMm=" + heightMm);
			job.print(doc, attributes);
			log.println("[print-agent] In:Success(SFP) printer=" + printerName);
		} catch (PrintException e) {
			throw new PrintException("Máy in từ chối lệnh in (SFP): " + e.getMessage());
		}
	}

	/**
	 * Lõi dùng chung cho cả 2 đường in ảnh ở trên — {@code areaMm} LUÔN bắt
	 * buộc (không còn nhánh "tin driver", xem lịch sử ở
	 * {@link #printImageWithWidthMm}).
	 *
	 * @param useMarkCorners đánh dấu 4 góc ảnh bằng 1 pixel đen
	 *   ({@link #markCorners}) để CHẶN driver tự "auto-crop" viền trắng
	 *   trước khi tính scale/vị trí — bài học xương máu ở
	 *   docs/pos-in-hoa-don.md mục 10.5-10.6 (case bill/XP-365B): driver
	 *   Seagull tính bounding box theo vùng KHÔNG-TRẮNG của ảnh (không theo
	 *   kích thước ảnh gốc) rồi mới scale-to-fit/định vị theo
	 *   {@code MediaPrintableArea} — nếu ảnh có khoảng trắng ở góc/viền
	 *   (rất dễ xảy ra với QR/chữ canh giữa như nhãn sản phẩm), driver sẽ
	 *   coi bounding box đó nhỏ hơn ảnh thật, khiến kết quả in NHÌN NHƯ bị
	 *   lệch vị trí dù request x/top hoàn toàn đúng — DỄ NHẦM là "lề cơ khí
	 *   tối thiểu không sửa được" nếu không loại trừ auto-crop trước (đã
	 *   nhầm 1 lần với queue nhãn `X365_Label_print`, xem lịch sử ở
	 *   {@link #printImageWithWidthMm}). Bill KHÔNG cần cờ này nữa (false)
	 *   vì số đo cuối đã cố định dựa trên phép đo ĐÃ loại trừ auto-crop từ
	 *   trước — markCorners lúc đó chỉ để lại vệt/đường kẻ không cần thiết.
	 * @param addMediaAttribute có add attribute {@code Media} (Stock hiện
	 *   driver báo là default) vào job hay không. ĐÃ TEST bỏ đi cho đường
	 *   nhãn (giả thuyết: add Media SAI 78.7mm gây mâu thuẫn với
	 *   {@code MediaPrintableArea} 50mm) — KHÔNG có tác dụng, lệch phải/dưới
	 *   ~4mm/~1mm y hệt lúc còn add. Đã loại trừ giả thuyết này — giữ tham
	 *   số lại để không phải sửa chữ ký method, nhưng cả 2 nhánh hiện đều
	 *   truyền {@code true} (không khác gì hành vi gốc).
	 * @param setResolutionAttribute có add attribute {@code PrinterResolution}
	 *   (203x203dpi) vào job hay không — bill giữ {@code true} (đã tune từ
	 *   trước, tránh regression). Nhãn đang test {@code false} (.NET
	 *   PrintDocument KHÔNG hề set resolution mà vẫn in gần đúng — đây là
	 *   biến CUỐI CÙNG chưa loại trừ giữa 2 đường javax.print vs .NET, xem
	 *   docs/pos-in-nhan-san-pham.md).
	 */
	private void printImage(
			String printerName, BufferedImage rawImage, PrintableAreaMm areaMm, boolean useMarkCorners,
			boolean addMediaAttribute, boolean setResolutionAttribute)
			throws PrinterNotFoundException, PrintException {
		PrintService target = findByName(printerName);
		if (target == null) {
			throw new PrinterNotFoundException(printerName);
		}

		BufferedImage image = useMarkCorners ? markCorners(rawImage) : rawImage;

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

		// BẮT BUỘC yêu cầu rõ độ phân giải in cao nhất máy in hỗ trợ (đường
		// bill) — không gửi job KHÔNG kèm attribute vì khi đó driver tự chọn
		// chế độ mặc định của NÓ (có thể là Draft/độ phân giải thấp gây mờ,
		// không nhất thiết là độ phân giải gốc của đầu in) — đã gặp thật lúc
		// test (chữ mờ, đứt nét dù ảnh gốc rất nét).
		//
		// Đường nhãn ĐANG TEST bỏ attribute này (setResolutionAttribute=false)
		// — biến cuối cùng chưa loại trừ khi so với .NET PrintDocument (hoàn
		// toàn không set resolution mà vẫn in gần đúng, xem
		// docs/pos-in-nhan-san-pham.md).
		PrintRequestAttributeSet attributes = new HashPrintRequestAttributeSet();
		PrinterResolution bestResolution = findBestResolution(target);
		if (setResolutionAttribute && bestResolution != null) {
			attributes.add(bestResolution);
		}

		// BẮT BUỘC chỉ rõ MediaPrintableArea (vùng in mong muốn, mm) — đã thử
		// gửi PNG KHÔNG kèm attribute này: driver dùng margin mặc định kiểu
		// tài liệu văn phòng (rất lớn so với khổ giấy hẹp), co ảnh xuống còn
		// vài mm, gần như không đọc được (xem docs mục 10, case XP-365B).
		//
		// addMediaAttribute=false (đường nhãn): KHÔNG add "defaultMedia" vào
		// attributes. Lý do: test thật cho thấy javax.print ĐỌC SAI khổ
		// Media của Stock die-cut (báo 78.7mm dù thật 50mm — xem
		// printImageWithWidthMm()); nghi chính việc add Media SAI này (dù
		// chỉ định để "chọn Stock") khiến driver nhận 2 tín hiệu mâu thuẫn
		// (Media nói trang rộng 78.7mm, MediaPrintableArea nói vùng in
		// 50mm) rồi tự dàn xếp ra kết quả lệch — so sánh với bản in qua
		// .NET PrintDocument (hoàn toàn ngoài JDK, KHÔNG set Media gì cả,
		// chỉ vẽ đầy PageBounds) cho kết quả gần đúng, chỉ lệch rất nhẹ —
		// xem docs/pos-in-nhan-san-pham.md. Không add Media vẫn in đúng
		// Stock đang active của queue (Windows tự dùng default hiện tại của
		// queue, giống cách .NET không cần set PaperSize mà vẫn đúng).
		javax.print.attribute.standard.Media defaultMedia = (javax.print.attribute.standard.Media) target
				.getDefaultAttributeValue(javax.print.attribute.standard.Media.class);
		if (addMediaAttribute && defaultMedia != null) {
			attributes.add(defaultMedia);
		}
		if (defaultMedia instanceof javax.print.attribute.standard.MediaSizeName) {
			// CHỈ để log đối chiếu/chẩn đoán — KHÔNG dùng giá trị này để tính
			// MediaPrintableArea (xem comment ở trên).
			javax.print.attribute.standard.MediaSize mediaSize = javax.print.attribute.standard.MediaSize
					.getMediaSizeForName((javax.print.attribute.standard.MediaSizeName) defaultMedia);
			if (mediaSize != null) {
				log.println("[print-agent] Chan_doan:DriverBaoMediaWidthMm=" + mediaSize.getX(javax.print.attribute.Size2DSyntax.MM)
						+ " (KHONG dung de tinh, chi doi chieu — xem lich su o printImageWithWidthMm())");
			}
		}

		// javax.print.attribute.standard.MediaPrintableArea BẮT BUỘC x/y >= 0
		// và width/height > 0 — ném IllegalArgumentException ngay khi tạo nếu
		// vi phạm (đã gặp thật: FE gửi lệch âm để thử "dịch ra ngoài mép vật
		// lý" bù lề cơ khí, job lỗi ngay, KHÔNG in được gì). Kẹp về 0 thay vì
		// để crash — nếu người dùng cố tình nhập âm (hiểu sai công dụng ô
		// "Lệch trái/trên"), quan trọng hơn là job vẫn chạy (dù canh chưa
		// đúng) để còn nhìn thấy kết quả mà điều chỉnh tiếp, thay vì mất luôn
		// tín hiệu debug vì lỗi 400 khó hiểu.
		float startXMm = Math.max(0f, areaMm.startXMm);
		float topMarginMm = Math.max(0f, areaMm.topMarginMm);
		if (startXMm != areaMm.startXMm || topMarginMm != areaMm.topMarginMm) {
			log.println("[print-agent] Canh_bao:LechAmBiKep requestedStartXMm=" + areaMm.startXMm
					+ " requestedTopMarginMm=" + areaMm.topMarginMm + " → kep ve 0 (MediaPrintableArea khong nhan toa do am)");
		}

		float scaleMmPerPx = areaMm.imageableWidthMm / image.getWidth();
		float imageableHeightMm = image.getHeight() * scaleMmPerPx;
		attributes.add(new javax.print.attribute.standard.MediaPrintableArea(
				startXMm, topMarginMm, areaMm.imageableWidthMm, imageableHeightMm,
				javax.print.attribute.Size2DSyntax.MM));
		log.println("[print-agent] MediaPrintableArea startXMm=" + startXMm
				+ " topMarginMm=" + topMarginMm + " imageableWidthMm=" + areaMm.imageableWidthMm
				+ " imageableHeightMm=" + imageableHeightMm);

		String resolutionLog = !setResolutionAttribute
				? "mac_dinh_driver(khong_request)"
				: bestResolution == null
						? "mac_dinh_driver(khong_tim_thay_option)"
						: bestResolution.getCrossFeedResolution(PrinterResolution.DPI) + "x"
								+ bestResolution.getFeedResolution(PrinterResolution.DPI) + "dpi";
		log.println("[print-agent] In:Start(PNG) printer=" + printerName + " image=" + image.getWidth() + "x" + image.getHeight()
				+ " bytes=" + pngBytes.length + " resolution=" + resolutionLog);
		job.print(doc, attributes);
		log.println("[print-agent] In:Success printer=" + printerName);
	}

	/** Vùng in mong muốn (mm) — bill dùng số đo hardcode, nhãn dùng số FE cấu hình, xem {@link #printImage(String, BufferedImage, PrintableAreaMm)}. */
	private static final class PrintableAreaMm {
		final float startXMm;
		final float topMarginMm;
		final float imageableWidthMm;

		PrintableAreaMm(float startXMm, float topMarginMm, float imageableWidthMm) {
			this.startXMm = startXMm;
			this.topMarginMm = topMarginMm;
			this.imageableWidthMm = imageableWidthMm;
		}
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
