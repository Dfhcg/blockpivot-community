import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;

/**
 * 厂商侧激活码签发工具（CLI）。用法：
 *
 *   1) 生成密钥对（一次，把公钥内嵌进 daemon，私钥保密）：
 *        java tools/LicenseIssuer.java keygen  ./keys
 *     产出 keys/license-private.pem（PKCS#8, base64）、keys/license-public.b64（SPKI, base64）
 *
 *   2) 签发激活码：
 *        java tools/LicenseIssuer.java issue ./keys/license-private.pem pro 8 365
 *     参数：私钥 档位(pro|business) 席位数 有效天数
 *     输出一行激活码，发给客户在面板里激活。
 */
public final class LicenseIssuer {
    public static void main(String[] args) throws Exception {
        if (args.length < 1) { usage(); return; }
        switch (args[0]) {
            case "keygen" -> keygen(args.length > 1 ? args[1] : ".");
            case "issue" -> issue(args);
            default -> usage();
        }
    }

    private static void keygen(String dir) throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("Ed25519");
        KeyPair pair = gen.generateKeyPair();
        Path out = Path.of(dir);
        Files.createDirectories(out);
        Files.writeString(out.resolve("license-public.b64"),
            Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
        Files.writeString(out.resolve("license-private.pem"),
            "-----BEGIN PRIVATE KEY-----\n"
            + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pair.getPrivate().getEncoded())
            + "\n-----END PRIVATE KEY-----\n");
        System.out.println("已生成：");
        System.out.println("  公钥 " + out.resolve("license-public.b64") + "  （内嵌进 daemon: BP_LICENSE_PUBLIC_KEY）");
        System.out.println("  私钥 " + out.resolve("license-private.pem") + "  （务必保密，勿分发）");
        System.out.println("\n公钥（base64 SPKI）：");
        System.out.println(Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
    }

    private static void issue(String[] args) throws Exception {
        if (args.length < 5) { usage(); return; }
        String privatePath = args[1];
        String plan = args[2].toLowerCase(Locale.ROOT);
        int seats = Integer.parseInt(args[3]);
        long days = Long.parseLong(args[4]);
        if (!plan.equals("pro") && !plan.equals("business")) throw new IllegalArgumentException("档位需为 pro 或 business");
        if (seats < 1) throw new IllegalArgumentException("席位数需 >= 1");

        PrivateKey key = loadPrivate(privatePath);
        Instant issued = Instant.now();
        Instant expires = issued.plus(Duration.ofDays(days));
        String code = "C" + Long.toString(System.currentTimeMillis(), 36).toUpperCase(Locale.ROOT);
        String nonce = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(java.util.UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));

        String payload = "code=" + code + "|plan=" + plan + "|seats=" + seats
            + "|expires=" + expires + "|issued=" + issued + "|nonce=" + nonce;
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(key);
        signer.update(payload.getBytes(StandardCharsets.UTF_8));
        String signatureB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
        String payloadB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));

        System.out.println("档位=" + plan + " 席位=" + seats + " 有效期至=" + expires);
        System.out.println("激活码：");
        System.out.println("BP1-" + payloadB64 + "." + signatureB64);
    }

    private static PrivateKey loadPrivate(String path) throws Exception {
        String pem = Files.readString(Path.of(path), StandardCharsets.UTF_8);
        String base64 = pem.replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "").replaceAll("\\s", "");
        byte[] der = Base64.getDecoder().decode(base64);
        return KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    private static void usage() {
        System.out.println("""
            用法：
              生成密钥对: java tools/LicenseIssuer.java keygen <输出目录>
              签发激活码: java tools/LicenseIssuer.java issue <私钥路径> <pro|business> <席位数> <有效天数>
            示例：
              java tools/LicenseIssuer.java keygen ./keys
              java tools/LicenseIssuer.java issue ./keys/license-private.pem pro 8 365
            """);
    }
}
