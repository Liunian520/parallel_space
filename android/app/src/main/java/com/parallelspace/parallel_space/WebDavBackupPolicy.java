package com.parallelspace.parallel_space;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * WebDAV 端到端加密云备份纯策略与信封加解密（PBKDF2-HMAC-SHA256 + AES-256-GCM，不依赖 Android SDK）。
 */
public final class WebDavBackupPolicy {
    public static final String DEFAULT_REMOTE_PATH = "/AlterEgo/alter_ego_backup.json.enc";
    public static final byte[] ENVELOPE_MAGIC = "AEWD1".getBytes(StandardCharsets.US_ASCII);
    public static final int SALT_LEN = 16;
    public static final int IV_LEN = 12;
    public static final int TAG_BITS = 128;
    public static final int PBKDF2_ITERATIONS = 100_000;
    public static final int MIN_PASSPHRASE_LEN = 4;

    private WebDavBackupPolicy() {}

    public static String normalizeServerUrl(String raw) {
        if (raw == null) throw new IllegalArgumentException("请填写 WebDAV 服务器地址");
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("请填写 WebDAV 服务器地址");
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("WebDAV 地址格式无效");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
        String host = uri.getHost() == null ? "" : uri.getHost().trim();
        if (host.isEmpty()) throw new IllegalArgumentException("WebDAV 地址缺少主机名");
        if (uri.getRawUserInfo() != null && !uri.getRawUserInfo().isEmpty()) {
            throw new IllegalArgumentException("请不要把账号密码直接写在 URL 中");
        }
        if ((uri.getRawQuery() != null && !uri.getRawQuery().isEmpty())
                || (uri.getRawFragment() != null && !uri.getRawFragment().isEmpty())
                || trimmed.contains("?")
                || trimmed.contains("#")) {
            throw new IllegalArgumentException("WebDAV 地址不能包含查询参数或锚点");
        }
        if ("https".equals(scheme)) {
            // 始终允许 HTTPS
        } else if ("http".equals(scheme)) {
            if (!ClonePrivacyPolicy.shouldBypassProxy(host, true)) {
                throw new IllegalArgumentException("公网 WebDAV 请使用 https://（仅局域网或本机允许 http://）");
            }
        } else {
            throw new IllegalArgumentException("仅支持 https:// 或局域网 http:// 地址");
        }
        String clean = uri.toString();
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        return clean;
    }

    public static String normalizeRemotePath(String raw) {
        String p = raw == null ? "" : raw.trim().replace('\\', '/');
        if (p.isEmpty()) return DEFAULT_REMOTE_PATH;
        if (!p.startsWith("/")) p = "/" + p;
        while (p.contains("//")) p = p.replace("//", "/");
        if (p.contains("..")
                || p.contains("?")
                || p.contains("#")
                || p.contains("\r")
                || p.contains("\n")
                || p.endsWith("/")) {
            throw new IllegalArgumentException("远端文件路径不合法（请指定备份文件名）");
        }
        return p;
    }

    public static String encodePathSegments(String remotePath) {
        String norm = normalizeRemotePath(remotePath);
        String[] parts = norm.split("/");
        StringBuilder sb = new StringBuilder(norm.length() + 8);
        for (int i = 0; i < parts.length; i++) {
            String seg = parts[i];
            if (seg == null || seg.isEmpty()) continue;
            sb.append('/').append(encodePathSegment(seg));
        }
        return sb.length() == 0 ? "/" : sb.toString();
    }

    public static String encodePathSegment(String segment) {
        if (segment == null || segment.isEmpty()) return "";
        byte[] bytes = segment.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length);
        for (byte b : bytes) {
            int c = b & 0xFF;
            boolean unreserved = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '.' || c == '_' || c == '~';
            if (unreserved) {
                sb.append((char) c);
            } else {
                sb.append('%');
                sb.append(Character.toUpperCase(Character.forDigit((c >>> 4) & 0xF, 16)));
                sb.append(Character.toUpperCase(Character.forDigit(c & 0xF, 16)));
            }
        }
        return sb.toString();
    }

    public static String buildTargetUrl(String serverUrl, String remotePath) {
        return normalizeServerUrl(serverUrl) + encodePathSegments(remotePath);
    }

    public static String buildBasicAuthHeader(String username, String password) {
        String u = username == null ? "" : username;
        String p = password == null ? "" : password;
        String creds = u + ":" + p;
        return "Basic " + FileIoCompat.encodeBase64(creds.getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] encryptEnvelope(byte[] plain, String passphrase, SecureRandom rng) throws Exception {
        if (plain == null) throw new IllegalArgumentException("plain");
        if (passphrase == null || passphrase.length() < MIN_PASSPHRASE_LEN) {
            throw new IllegalArgumentException("加密口令至少需要 " + MIN_PASSPHRASE_LEN + " 位");
        }
        SecureRandom rand = rng == null ? new SecureRandom() : rng;
        byte[] salt = new byte[SALT_LEN];
        byte[] iv = new byte[IV_LEN];
        rand.nextBytes(salt);
        rand.nextBytes(iv);
        SecretKey key = deriveKey(passphrase, salt);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
        byte[] ct = cipher.doFinal(plain);
        byte[] out = new byte[ENVELOPE_MAGIC.length + SALT_LEN + IV_LEN + ct.length];
        int pos = 0;
        System.arraycopy(ENVELOPE_MAGIC, 0, out, pos, ENVELOPE_MAGIC.length);
        pos += ENVELOPE_MAGIC.length;
        System.arraycopy(salt, 0, out, pos, SALT_LEN);
        pos += SALT_LEN;
        System.arraycopy(iv, 0, out, pos, IV_LEN);
        pos += IV_LEN;
        System.arraycopy(ct, 0, out, pos, ct.length);
        return out;
    }

    public static byte[] decryptEnvelope(byte[] blob, String passphrase) throws Exception {
        if (passphrase == null || passphrase.length() < MIN_PASSPHRASE_LEN) {
            throw new IllegalArgumentException("解密口令至少需要 " + MIN_PASSPHRASE_LEN + " 位");
        }
        int headerLen = ENVELOPE_MAGIC.length + SALT_LEN + IV_LEN;
        if (blob == null || blob.length <= headerLen + 16) {
            throw new IllegalArgumentException("云端备份文件损坏或格式不匹配");
        }
        for (int i = 0; i < ENVELOPE_MAGIC.length; i++) {
            if (blob[i] != ENVELOPE_MAGIC[i]) {
                throw new IllegalArgumentException("不是 Alter Ego 加密备份文件");
            }
        }
        byte[] salt = new byte[SALT_LEN];
        byte[] iv = new byte[IV_LEN];
        int pos = ENVELOPE_MAGIC.length;
        System.arraycopy(blob, pos, salt, 0, SALT_LEN);
        pos += SALT_LEN;
        System.arraycopy(blob, pos, iv, 0, IV_LEN);
        pos += IV_LEN;
        byte[] ct = new byte[blob.length - pos];
        System.arraycopy(blob, pos, ct, 0, ct.length);

        SecretKey key = deriveKey(passphrase, salt);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
        return cipher.doFinal(ct);
    }

    private static SecretKey deriveKey(String passphrase, byte[] salt) throws Exception {
        SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        PBEKeySpec spec = new PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, 256);
        byte[] encoded = factory.generateSecret(spec).getEncoded();
        return new SecretKeySpec(encoded, "AES");
    }
}
