package com.ticketcloud.payment.wechat;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

import org.springframework.stereotype.Component;

@Component
public class WechatPayCrypto {

    private static final String RSA = "RSA";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int TAG_BITS = 128;

    public String sign(String message, PrivateKey key) {
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(key);
            signature.update(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (Exception e) {
            throw new WechatPayException(500, "SIGN_ERROR", "签名失败", e);
        }
    }

    public boolean verify(String message, String signatureBase64, PublicKey key) {
        try {
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(key);
            signature.update(message.getBytes(StandardCharsets.UTF_8));
            return signature.verify(Base64.getDecoder().decode(signatureBase64));
        } catch (Exception e) {
            return false;
        }
    }

    public String encrypt(String plaintext, String apiV3Key, String associatedData, String nonce) {
        byte[] key = keyBytes(apiV3Key);
        byte[] nonceBytes = nonceBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonceBytes));
            if (associatedData != null) {
                cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            }
            return Base64.getEncoder().encodeToString(
                    cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "加密失败", e);
        }
    }

    public String decrypt(String ciphertextBase64, String apiV3Key, String associatedData, String nonce) {
        byte[] key = keyBytes(apiV3Key);
        byte[] nonceBytes = nonceBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonceBytes));
            if (associatedData != null) {
                cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            }
            byte[] plain = cipher.doFinal(Base64.getDecoder().decode(ciphertextBase64));
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new WechatPayException(400, "DECRYPT_ERROR", "回调数据解密失败", e);
        }
    }

    public KeyPair generateKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(RSA);
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "生成密钥失败", e);
        }
    }

    public PublicKey derivePublicKey(PrivateKey privateKey) {
        try {
            RSAPrivateCrtKey crtKey = (RSAPrivateCrtKey) privateKey;
            return KeyFactory.getInstance(RSA)
                    .generatePublic(new RSAPublicKeySpec(crtKey.getModulus(), crtKey.getPublicExponent()));
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "推导公钥失败", e);
        }
    }

    public PrivateKey readPrivateKey(Path path) {
        try {
            String pem = Files.readString(path, StandardCharsets.US_ASCII)
                    .replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .replaceAll("\\s", "");
            byte[] der = Base64.getDecoder().decode(pem);
            return KeyFactory.getInstance(RSA).generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "读取私钥失败: " + path, e);
        }
    }

    public PublicKey readPublicKey(Path path) {
        try {
            String pem = Files.readString(path, StandardCharsets.US_ASCII)
                    .replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "")
                    .replaceAll("\\s", "");
            byte[] der = Base64.getDecoder().decode(pem);
            return KeyFactory.getInstance(RSA).generatePublic(new X509EncodedKeySpec(der));
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "读取公钥失败: " + path, e);
        }
    }

    public void writePrivateKey(Path path, PrivateKey key) {
        write(path, "-----BEGIN PRIVATE KEY-----", key.getEncoded(), "-----END PRIVATE KEY-----");
    }

    public void writePublicKey(Path path, PublicKey key) {
        write(path, "-----BEGIN PUBLIC KEY-----", key.getEncoded(), "-----END PUBLIC KEY-----");
    }

    private void write(Path path, String begin, byte[] der, String end) {
        try {
            Files.createDirectories(path.toAbsolutePath().getParent());
            String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                    .encodeToString(der);
            String pem = begin + "\n" + body + "\n" + end + "\n";
            Files.writeString(path, pem, StandardCharsets.US_ASCII,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (FileAlreadyExistsException e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "写入密钥失败，文件已存在: " + path, e);
        } catch (Exception e) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "写入密钥失败: " + path, e);
        }
    }

    private byte[] nonceBytes(String nonce) {
        byte[] bytes = nonce == null ? new byte[0] : nonce.getBytes(StandardCharsets.UTF_8);
        if (bytes.length != 12) {
            throw new WechatPayException(400, "PARAM_ERROR", "nonce 必须是 12 字节");
        }
        return bytes;
    }

    private byte[] keyBytes(String apiV3Key) {
        byte[] bytes = apiV3Key == null ? new byte[0] : apiV3Key.getBytes(StandardCharsets.UTF_8);
        if (bytes.length != 32) {
            throw new WechatPayException(500, "SYSTEM_ERROR", "apiV3Key 必须是 32 字节");
        }
        return bytes;
    }
}
