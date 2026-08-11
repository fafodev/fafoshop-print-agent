package fafoshop.printagent;

import java.util.List;

import com.sun.net.httpserver.HttpExchange;

/**
 * Xử lý CORS cho HTTP server nội bộ — CHỈ allow đúng origin frontend đã cấu
 * hình (không phải "*"), để trang web lạ không tự gọi được vào agent (in
 * bậy/spam máy in). Vì mọi request thật ({@code POST /print} có
 * {@code Content-Type: application/json}) đều là "non-simple request" theo
 * chuẩn CORS, trình duyệt LUÔN preflight bằng {@code OPTIONS} trước — chỉ
 * cần agent từ chối đúng ở bước preflight là trình duyệt tự chặn request
 * thật, không cần thêm token/API key cho MVP.
 *
 * Cũng trả header {@code Access-Control-Allow-Private-Network: true} —
 * Chrome (từ bản ~104) preflight thêm bước "Private Network Access" khi
 * trang public (https://domain-thật) gọi vào địa chỉ private/loopback
 * (127.0.0.1) như agent này; thiếu header này Chrome sẽ chặn ngay cả khi
 * origin đã được allow — xem docs/pos-in-hoa-don.md.
 */
final class CorsSupport {

	private final List<String> allowedOrigins;

	CorsSupport(List<String> allowedOrigins) {
		this.allowedOrigins = allowedOrigins;
	}

	/**
	 * Áp header CORS phù hợp nếu origin của request nằm trong allow-list.
	 *
	 * @return true nếu origin hợp lệ (hoặc request không có Origin — vd gọi
	 *         trực tiếp bằng curl lúc test), false nếu origin bị từ chối.
	 */
	boolean applyHeaders(HttpExchange exchange) {
		String origin = exchange.getRequestHeaders().getFirst("Origin");

		exchange.getResponseHeaders().add("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
		exchange.getResponseHeaders().add("Access-Control-Allow-Headers", "Content-Type");
		exchange.getResponseHeaders().add("Access-Control-Allow-Private-Network", "true");

		if (origin == null) {
			// không có Origin (curl/Postman/test cục bộ) — không phải request từ
			// trình duyệt, không cần chặn.
			return true;
		}

		if (allowedOrigins.contains(origin)) {
			exchange.getResponseHeaders().add("Access-Control-Allow-Origin", origin);
			return true;
		}

		return false;
	}

	/** true nếu là request OPTIONS (preflight) — gọi trước khi xử lý handler thật. */
	static boolean isPreflight(HttpExchange exchange) {
		return "OPTIONS".equalsIgnoreCase(exchange.getRequestMethod());
	}
}
