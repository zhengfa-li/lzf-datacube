package com.ndicsh.datax.api.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/** 每条数据源独立随机 IV。密钥保存在数据库之外，随部署单独备份。 */
@Component
public class SecretStore {
    private static final int IV_BYTES = 12;
    private static final int KEY_BYTES = 32;
    private static final int TAG_BITS = 128;
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;

    public SecretStore(@Value("${datax.key-file}") Path file) throws IOException {
        if (!Files.exists(file)) {
            Files.createDirectories(file.toAbsolutePath().getParent());
            byte[] bytes = new byte[KEY_BYTES];
            random.nextBytes(bytes);
            Files.write(file, bytes, StandardOpenOption.CREATE_NEW);
        }
        byte[] bytes = Files.readAllBytes(file);
        BusinessException.require(bytes.length == KEY_BYTES, "数据源密钥格式错误");
        this.key = new SecretKeySpec(bytes, "AES");
    }

    public String seal(String value) {
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        byte[] encrypted = crypt(Cipher.ENCRYPT_MODE, iv, value.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + encrypted.length)
                .put(iv).put(encrypted).array());
    }

    public String open(String value) {
        BusinessException.require(value != null, "数据源凭据缺失，请重新设置密码");
        ByteBuffer buffer;
        try {
            buffer = ByteBuffer.wrap(Base64.getDecoder().decode(value));
        } catch (IllegalArgumentException e) {
            throw new BusinessException("数据源凭据格式错误，请重新设置密码", e);
        }
        BusinessException.require(buffer.remaining() >= IV_BYTES + TAG_BITS / Byte.SIZE,
                "数据源凭据不完整，请重新设置密码");
        byte[] iv = new byte[IV_BYTES];
        buffer.get(iv);
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return new String(crypt(Cipher.DECRYPT_MODE, iv, bytes), StandardCharsets.UTF_8);
    }

    private byte[] crypt(int mode, byte[] iv, byte[] input) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, iv));
            return cipher.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new BusinessException("数据源凭据处理失败，请检查密钥文件", e);
        }
    }
}
