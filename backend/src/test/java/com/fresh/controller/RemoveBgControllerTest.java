package com.fresh.controller;

import com.fresh.common.Result;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 抠图接口契约测试：鉴权由拦截器负责，这里覆盖文件校验、落盘与返回协议。
 *
 * <p>前端已改为 canvas 本地抠图，但接口仍对外开放给商家/管理员调用，
 * 因此「空文件 / 超限 / 类型不符 / 解析失败」四条拒绝路径与成功路径都需要锁住。</p>
 */
class RemoveBgControllerTest {

    @TempDir
    Path tempDir;

    private RemoveBgController controller;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        controller = new RemoveBgController();
        ReflectionTestUtils.setField(controller, "uploadDir", tempDir.toString());
        // 上传频控是新增依赖：单测无人登录（UserContext.userId 为空），真实 UploadGuard 直接放行
        ReflectionTestUtils.setField(controller, "uploadGuard", new com.fresh.common.UploadGuard());
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    @DisplayName("HTTP 契约：POST /api/upload/remove-bg 路由与返回体")
    void httpEndpointMapped() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "product.png", "image/png", pngBytes(64, 64, Color.WHITE));

        MvcResult result = mockMvc.perform(multipart("/api/upload/remove-bg").file(file))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn();

        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(body.contains("\"data\":\"/products/rb_"), "返回协议不符: " + body);
    }

    @Test
    @DisplayName("成功：PNG 上传 → 返回 /products/rb_*.png 且文件已落盘")
    void removesBackgroundAndWritesPng() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "product.png", "image/png", pngBytes(64, 64, Color.WHITE));

        Result<String> result = controller.removeBackground(file);

        assertEquals(200, result.getCode());
        String url = result.getData();
        assertNotNull(url);
        assertTrue(url.matches("^/products/rb_[0-9a-f]{16}\\.png$"), "返回协议不符: " + url);
        Path written = tempDir.resolve("products").resolve(url.substring("/products/".length()));
        assertTrue(Files.exists(written), "抠图结果应落盘");
        assertTrue(Files.size(written) > 0);
    }

    @Test
    @DisplayName("校验：空文件 → 明确提示")
    void emptyFileRejected() {
        MockMultipartFile empty = new MockMultipartFile("file", "empty.png", "image/png", new byte[0]);

        Result<String> result = controller.removeBackground(empty);

        assertEquals(500, result.getCode());
        assertTrue(result.getMessage().contains("请选择"));
    }

    @Test
    @DisplayName("校验：超过 5MB → 拒绝")
    void oversizedFileRejected() {
        MockMultipartFile big = new MockMultipartFile(
                "file", "big.png", "image/png", new byte[5 * 1024 * 1024 + 1]);

        Result<String> result = controller.removeBackground(big);

        assertEquals(500, result.getCode());
        assertTrue(result.getMessage().contains("5MB"));
    }

    @Test
    @DisplayName("校验：文件头不是 JPG/PNG/WebP → 拒绝（按魔数判定，不信任 Content-Type）")
    void unsupportedContentTypeRejected() {
        MockMultipartFile gif = new MockMultipartFile("file", "a.gif", "image/gif", new byte[]{1, 2, 3});

        Result<String> result = controller.removeBackground(gif);

        assertEquals(500, result.getCode());
        assertTrue(result.getMessage().contains("JPG"));
    }

    @Test
    @DisplayName("容错：PNG 内容但声明为 octet-stream → 仍可抠图（与镜像魔数口径一致）")
    void octetStreamPngAccepted() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "product.bin", "application/octet-stream", pngBytes(64, 64, Color.WHITE));

        Result<String> result = controller.removeBackground(file);

        assertEquals(200, result.getCode());
        assertTrue(result.getData().matches("^/products/rb_[0-9a-f]{16}\\.png$"));
    }

    @Test
    @DisplayName("解析失败：完整 PNG 签名但内容损坏 → 返回可指导的错误而不是抛异常")
    void corruptImageRejected() {
        MockMultipartFile broken = new MockMultipartFile(
                "file", "broken.png", "image/png",
                new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0});

        Result<String> result = controller.removeBackground(broken);

        assertEquals(500, result.getCode());
        assertTrue(result.getMessage().contains("解析失败"));
        assertFalse(Files.exists(tempDir.resolve("products")), "失败时不应留下半成品目录");
    }

    private static byte[] pngBytes(int width, int height, Color color) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, width, height);
        g.setColor(Color.RED);
        g.fillRect(width / 4, height / 4, width / 2, height / 2);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
