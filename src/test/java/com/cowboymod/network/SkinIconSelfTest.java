package com.cowboymod.network;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;

public final class SkinIconSelfTest {
    public static void main(String[] args) throws IOException {
        byte[] original = png(64, 64);
        byte[] validated = SkinIconUploadPacket.validatedPng(original);
        if (validated == null || ImageIO.read(new ByteArrayInputStream(validated)).getWidth() != 64) {
            throw new AssertionError("Valid icon failed PNG round trip");
        }
        if (SkinIconUploadPacket.validatedPng(png(257, 64)) != null
                || SkinIconUploadPacket.validatedPng(new byte[512 * 1024 + 1]) != null) {
            throw new AssertionError("Accepted oversized icon");
        }
        for (byte[] invalid : new byte[][]{new byte[]{1, 2, 3}, Arrays.copyOf(original, 24)}) {
            try {
                if (SkinIconUploadPacket.validatedPng(invalid) != null) {
                    throw new AssertionError("Accepted malformed PNG");
                }
            } catch (IOException expected) {
                // The receiver rejects decoding failures.
            }
        }
    }

    private static byte[] png(int width, int height) throws IOException {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "PNG", output);
        return output.toByteArray();
    }
}
