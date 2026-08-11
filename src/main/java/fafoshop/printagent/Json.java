package fafoshop.printagent;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Tiện ích JSON tối giản, KHÔNG dùng thư viện ngoài (xem lý do trong
 * pom.xml) — chỉ đủ dùng cho đúng 2 hình dạng JSON mà agent này cần:
 *
 * <ul>
 *   <li>Object phẳng, key/value đều là chuỗi (request {@code /print}: {@code
 *   {"printerName":"...","content":"..."}}).</li>
 *   <li>Ghi JSON object phẳng với value là chuỗi/boolean/mảng chuỗi (mọi
 *   response của agent).</li>
 * </ul>
 *
 * KHÔNG phải JSON parser tổng quát — không hỗ trợ số, object lồng nhau, hay
 * mảng object. Nếu sau này cần hình dạng phức tạp hơn, cân nhắc thêm 1 thư
 * viện JSON thật thay vì mở rộng class này.
 */
final class Json {

	private Json() {
	}

	/** Parse object JSON phẳng thành Map&lt;String,String&gt; (bỏ qua field không phải chuỗi). */
	static Map<String, String> parseFlatObject(String json) {
		Map<String, String> result = new LinkedHashMap<>();
		if (json == null) {
			return result;
		}
		int[] pos = { 0 };
		skipWhitespace(json, pos);
		if (pos[0] >= json.length() || json.charAt(pos[0]) != '{') {
			return result;
		}
		pos[0]++;
		skipWhitespace(json, pos);
		if (pos[0] < json.length() && json.charAt(pos[0]) == '}') {
			return result;
		}
		while (pos[0] < json.length()) {
			skipWhitespace(json, pos);
			String key = parseString(json, pos);
			skipWhitespace(json, pos);
			expect(json, pos, ':');
			skipWhitespace(json, pos);
			String value = parseValueAsString(json, pos);
			result.put(key, value);
			skipWhitespace(json, pos);
			if (pos[0] < json.length() && json.charAt(pos[0]) == ',') {
				pos[0]++;
				continue;
			}
			break;
		}
		return result;
	}

	private static String parseValueAsString(String json, int[] pos) {
		char c = json.charAt(pos[0]);
		if (c == '"') {
			return parseString(json, pos);
		}
		// number/boolean/null — đọc thô tới dấu phân cách gần nhất, đủ dùng để
		// bỏ qua field không phải chuỗi mà agent không quan tâm.
		int start = pos[0];
		while (pos[0] < json.length() && ",}\n\r\t ".indexOf(json.charAt(pos[0])) < 0) {
			pos[0]++;
		}
		return json.substring(start, pos[0]);
	}

	private static String parseString(String json, int[] pos) {
		expect(json, pos, '"');
		StringBuilder sb = new StringBuilder();
		while (pos[0] < json.length()) {
			char c = json.charAt(pos[0]++);
			if (c == '"') {
				return sb.toString();
			}
			if (c == '\\' && pos[0] < json.length()) {
				char esc = json.charAt(pos[0]++);
				switch (esc) {
					case 'n': sb.append('\n'); break;
					case 'r': sb.append('\r'); break;
					case 't': sb.append('\t'); break;
					case '"': sb.append('"'); break;
					case '\\': sb.append('\\'); break;
					case '/': sb.append('/'); break;
					case 'u':
						String hex = json.substring(pos[0], pos[0] + 4);
						sb.append((char) Integer.parseInt(hex, 16));
						pos[0] += 4;
						break;
					default: sb.append(esc);
				}
			} else {
				sb.append(c);
			}
		}
		throw new IllegalArgumentException("Chuỗi JSON không kết thúc đúng (thiếu dấu \").");
	}

	private static void expect(String json, int[] pos, char expected) {
		if (pos[0] >= json.length() || json.charAt(pos[0]) != expected) {
			throw new IllegalArgumentException("JSON không hợp lệ, mong đợi ký tự '" + expected + "' tại vị trí " + pos[0]);
		}
		pos[0]++;
	}

	private static void skipWhitespace(String json, int[] pos) {
		while (pos[0] < json.length() && Character.isWhitespace(json.charAt(pos[0]))) {
			pos[0]++;
		}
	}

	/** Escape 1 chuỗi để nhúng an toàn vào JSON string. */
	static String escape(String value) {
		if (value == null) {
			return "";
		}
		StringBuilder sb = new StringBuilder(value.length() + 8);
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			switch (c) {
				case '"': sb.append("\\\""); break;
				case '\\': sb.append("\\\\"); break;
				case '\n': sb.append("\\n"); break;
				case '\r': sb.append("\\r"); break;
				case '\t': sb.append("\\t"); break;
				default:
					if (c < 0x20) {
						sb.append(String.format("\\u%04x", (int) c));
					} else {
						sb.append(c);
					}
			}
		}
		return sb.toString();
	}

	/** Builder nhỏ gọn cho object JSON phẳng dùng ở response. */
	static final class ObjectBuilder {

		private final StringBuilder sb = new StringBuilder("{");
		private boolean first = true;

		private void separator() {
			if (!first) {
				sb.append(',');
			}
			first = false;
		}

		ObjectBuilder putString(String key, String value) {
			separator();
			sb.append('"').append(escape(key)).append("\":");
			sb.append(value == null ? "null" : ("\"" + escape(value) + "\""));
			return this;
		}

		ObjectBuilder putBoolean(String key, boolean value) {
			separator();
			sb.append('"').append(escape(key)).append("\":").append(value);
			return this;
		}

		ObjectBuilder putStringArray(String key, Iterable<String> values) {
			separator();
			sb.append('"').append(escape(key)).append("\":[");
			boolean firstItem = true;
			for (String v : values) {
				if (!firstItem) {
					sb.append(',');
				}
				firstItem = false;
				sb.append('"').append(escape(v)).append('"');
			}
			sb.append(']');
			return this;
		}

		String build() {
			return sb.append('}').toString();
		}
	}
}
