package com.cowboymod.client;

public final class SkinIconExportSelfTest {
    public static void main(String[] args) {
        var batch = new SkinIconExporter.ExportBatch(636);
        for (int left = 635; left > 0; left--) {
            if (batch.finishOne()) throw new AssertionError("Premature cache write with " + left + " pending");
        }
        if (!batch.finishOne() || batch.finishOne()) throw new AssertionError("Expected one completion");

        var old = new SkinIconExporter.ExportBatch(2);
        var next = new SkinIconExporter.ExportBatch(1);
        if (old.finishOne() || !next.finishOne() || !old.finishOne()) {
            throw new AssertionError("Overlapping connections must have independent batches");
        }
        if (new SkinIconExporter.ExportBatch(0).finishOne()) throw new AssertionError("Empty export");
    }
}
