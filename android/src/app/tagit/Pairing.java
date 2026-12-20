package app.tagit;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/** Only accept an HTTPS origin; do not let a change of server carry an old access key. */
final class Pairing {
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]{32}");
    final String origin, key;
    private Pairing(String origin, String key) {
        this.origin = origin;
        this.key = key;
    }
    static Pairing parse(String source, String access, Pairing previous) {
        URI url;
        try { url = new URI(source.trim()); }
        catch (Exception e) { throw new IllegalArgumentException("请检查服务器网址"); }
        String path = url.getRawPath();
        if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null ||
                url.getPort() > 65535 || url.getPort() == 0 || url.getRawUserInfo() != null ||
                url.getRawQuery() != null || !(path == null || path.equals("") || path.equals("/"))) {
            throw new IllegalArgumentException("仅接受 HTTPS 根地址，如 https://tag.example.com");
        }
        String origin = "https://" + url.getHost().toLowerCase(Locale.ROOT)
                + (url.getPort() > 0 && url.getPort() != 443 ? ":" + url.getPort() : "");
        String fragment = url.getRawFragment();
        String key = access.trim();
        if (fragment != null) {
            if (!fragment.startsWith("key=") || !KEY.matcher(fragment.substring(4)).matches())
                throw new IllegalArgumentException("请粘贴完整的配对链接");
            if (!key.isEmpty() && !key.equals(fragment.substring(4)))
                throw new IllegalArgumentException("配对链接与填写的密钥不同");
            key = fragment.substring(4);
        }
        if (key.isEmpty() && previous != null && previous.origin.equals(origin)) key = previous.key;
        if (!KEY.matcher(key).matches()) throw new IllegalArgumentException("请输入该服务器的 32 位设备连接密钥");
        return new Pairing(origin, key);
    }
}
