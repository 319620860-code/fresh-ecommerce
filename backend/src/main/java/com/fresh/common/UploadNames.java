package com.fresh.common;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 上传文件名生成：以内容哈希命名，使「同一文件重复上传」自然去重。
 * 文件名仍保持原有前缀 + 16 位十六进制模式，不影响任何 URL 校验规则。
 */
public final class UploadNames {

    private UploadNames() {
    }

    /** 取 SHA-256 前 16 位十六进制（64bit），以内容指纹作为文件名。 */
    public static String contentFingerprint(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(bytes);
            return HexFormat.of().formatHex(hash).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** 形如 p_ab12cd34ef56abcd.jpg */
    public static String build(String prefix, byte[] bytes, String ext) {
        return prefix + "_" + contentFingerprint(bytes) + ext;
    }
}
