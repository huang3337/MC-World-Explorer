package com.mcworldexplorer.voxel.resource;

import org.junit.jupiter.api.Test;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TextureAtlasTest {
    @TempDir Path home;
    @Test void readsRawGrayscaleAndAlphaWithoutDisplayGammaConversion() throws Exception {
        // Two stored gray samples, 128 and 48, as gray, transparent-key gray, and gray/alpha PNGs.
        var samples=List.of(
                "iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAAAAADRSSBWAAAAC0lEQVR4nGNoMAAAATMAsR8r+RgAAAAASUVORK5CYII=",
                "iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAAAAADRSSBWAAAAAnRSTlMAMFBK/ZQAAAALSURBVHicY2gwAAABMwCxHyv5GAAAAABJRU5ErkJggg==",
                "iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAQAAABeK7cBAAAADUlEQVR4nGNoqDdgAAAD4gEwHAAGiwAAAABJRU5ErkJggg==");
        for(int i=0;i<samples.size();i++){
            var image=TextureAtlas.decode(java.util.Base64.getDecoder().decode(samples.get(i)),false);
            assertEquals(i==2?0x7f808080:0xff808080,image.getRGB(0,0));
            assertEquals(i==0?0xff303030:0x00303030,image.getRGB(1,0));
        }
    }

    @Test void missingAndCorruptPngFallBackWithoutBreakingThePalette() throws Exception {
        for(String reference:List.of("block/stone","block/missing")) {
            Path jar=home.resolve(reference.endsWith("stone")?"corrupt.jar":"missing.jar");
            List<String> faces=new ArrayList<>();
            for(String d:List.of("down","up","north","south","west","east"))faces.add("\""+d+"\":{\"texture\":\"#all\"}");
            Map<String,String> entries=Map.of(
                    "version.json","{\"id\":\"1.21.1\",\"world_version\":3955,\"pack_version\":{\"resource\":34}}",
                    "assets/minecraft/blockstates/stone.json","{\"variants\":{\"\":{\"model\":\"block/stone\"}}}",
                    "assets/minecraft/models/block/stone.json","{\"textures\":{\"all\":\""+reference+"\"},\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{"+String.join(",",faces)+"}}]}",
                    "assets/minecraft/textures/block/stone.png","deliberately invalid png");
            try(var output=new ZipOutputStream(Files.newOutputStream(jar))) {
                for(var e:entries.entrySet()){output.putNextEntry(new ZipEntry(e.getKey()));output.write(e.getValue().getBytes(StandardCharsets.UTF_8));output.closeEntry();}
            }
            try(var archive=ClientResourceArchive.open(jar,"1.21.1")) {
                var textures=BlockTextureSet.load(archive,List.of(new com.mcworldexplorer.voxel.data.BlockState("minecraft:stone",Map.of())),com.mcworldexplorer.voxel.io.CancellationSignal.NONE);
                var state=new com.mcworldexplorer.voxel.data.BlockState("minecraft:stone",Map.of());
                assertNull(textures.surfaces(state));assertTrue(textures.fallbackReason(state).contains("PNG"));
            }
        }
    }
    @Test void decodesPngAndRejectsMalformedOversizedAndAnimationStrips() throws Exception {
        assertEquals(16, TextureAtlas.decode(png(16,16)).getWidth());
        assertThrows(IOException.class, () -> TextureAtlas.decode(new byte[64]));
        assertThrows(IOException.class, () -> TextureAtlas.decode(png(TextureAtlas.MAX_IMAGE_SIZE+1,TextureAtlas.MAX_IMAGE_SIZE+1)));
        assertEquals(16,TextureAtlas.decode(png(16,32)).getHeight());
        assertThrows(IOException.class, () -> TextureAtlas.decode(png(16,31)));
        byte[] truncated = java.util.Arrays.copyOf(png(16,16), 35);
        assertThrows(IOException.class, () -> TextureAtlas.decode(truncated));
    }
    @Test void extrudesEdgesDeduplicatesAndBoundsAtlasStorage() throws Exception {
        BufferedImage image = new BufferedImage(2,2,BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0,0,0xFFFF0000); image.setRGB(1,0,0xFF00FF00);
        image.setRGB(0,1,0xFF0000FF); image.setRGB(1,1,0xFFFFFFFF);
        var builder = new TextureAtlas.Builder();
        var tile = builder.add("a", image);
        assertEquals(tile, builder.add("a", image));
        var atlas = builder.build(); int[] pixels = atlas.pixels();
        assertEquals(0xFFFF0000, pixels[0]); assertEquals(0xFF00FF00, pixels[3]);
        assertEquals(0xFF0000FF, pixels[3*atlas.width()]);
        pixels[0] = 0; assertEquals(0xFFFF0000, atlas.pixels()[0]);
        assertTrue(atlas.estimatedBytes() <= 4L*TextureAtlas.MAX_SIZE*TextureAtlas.MAX_SIZE);
        for (int i=1; i<TextureAtlas.MAX_TILES; i++) builder.add("x"+i,image);
        assertThrows(IOException.class, () -> builder.add("overflow",image));
        var large = new TextureAtlas.Builder();
        BufferedImage big = new BufferedImage(512,512,BufferedImage.TYPE_INT_ARGB);
        for (int i=0; i<49; i++) large.add("large"+i,big);
        assertThrows(IOException.class, () -> large.add("no-space",big));
    }
    @Test void compositesExplicitRgbWithoutChangingItsOpaqueBase() throws Exception {
        BufferedImage base = new BufferedImage(1,1,BufferedImage.TYPE_INT_ARGB);
        BufferedImage overlay = new BufferedImage(1,1,BufferedImage.TYPE_INT_ARGB);
        base.setRGB(0,0,0xFF806040); overlay.setRGB(0,0,0xFFFFFFFF);
        assertEquals(0xFF91BD59, BlockTextureSet.composite(base,-1,overlay,0x191BD59).getRGB(0,0));
        overlay.setRGB(0,0,0x00FFFFFF);
        assertEquals(0xFF806040, BlockTextureSet.composite(base,-1,overlay,0x191BD59).getRGB(0,0));
        base.setRGB(0,0,0x00806040);
        assertEquals(0x00806040, BlockTextureSet.composite(base,-1,null,-1).getRGB(0,0));
    }
    @Test void rectangularSpritesAndMetadataFrameSelectionRemainDistinct()throws Exception {
        var rectangle=TextureAtlas.decodeResource(png(32,16),Optional.empty());assertEquals(32,rectangle.getWidth());assertEquals(16,rectangle.getHeight());
        assertEquals(31,TextureAtlas.decodeResource(png(16,31),Optional.empty()).getHeight());
        var image=new BufferedImage(32,16,BufferedImage.TYPE_INT_ARGB);
        for(int y=0;y<16;y++)for(int x=0;x<32;x++)image.setRGB(x,y,x<16?0xFFFF0000:0xFF00FF00);
        var output=new ByteArrayOutputStream();ImageIO.write(image,"png",output);
        var frame=TextureAtlas.decodeResource(output.toByteArray(),Optional.of("{\"animation\":{\"frames\":[1,0]}}"));
        assertEquals(16,frame.getWidth());assertEquals(0xFF00FF00,frame.getRGB(0,0));
        assertThrows(IOException.class,()->TextureAtlas.decodeResource(output.toByteArray(),Optional.of("{\"animation\":{\"frames\":[2]}}")));
        assertThrows(IOException.class,()->TextureAtlas.decodeResource(output.toByteArray(),Optional.of("{\"animation\":{\"width\":0}}")));
    }
    @Test void overlayResolutionIsResampledInNormalizedTextureSpace()throws Exception {
        var base=new BufferedImage(2,1,BufferedImage.TYPE_INT_ARGB);base.setRGB(0,0,0xFFFF0000);base.setRGB(1,0,0xFF00FF00);
        var top=new BufferedImage(4,2,BufferedImage.TYPE_INT_ARGB);top.setRGB(3,1,0xFF0000FF);
        var result=BlockTextureSet.composite(base,-1,top,-1);assertEquals(4,result.getWidth());assertEquals(2,result.getHeight());
        assertEquals(0xFFFF0000,result.getRGB(1,1));assertEquals(0xFF00FF00,result.getRGB(2,1));assertEquals(0xFF0000FF,result.getRGB(3,1));
    }
    @Test void highResolutionRectanglesAndAnimationFramesKeepOriginalPixelsWithinTheSameAtlasBudget()throws Exception {
        var image=new BufferedImage(512,128,BufferedImage.TYPE_INT_ARGB);image.setRGB(511,127,0xFF123456);var output=new ByteArrayOutputStream();ImageIO.write(image,"png",output);
        var decoded=TextureAtlas.decodeResource(output.toByteArray(),Optional.empty());assertEquals(512,decoded.getWidth());assertEquals(128,decoded.getHeight());assertEquals(0xFF123456,decoded.getRGB(511,127));
        var builder=new TextureAtlas.Builder();var tile=builder.add("high",decoded);var atlas=builder.build();assertEquals(0xFF123456,atlas.pixels()[(tile.y()+127)*atlas.width()+tile.x()+511]);assertTrue(atlas.estimatedBytes()<=4L*2048*2048);
        var frames=new BufferedImage(1024,512,BufferedImage.TYPE_INT_ARGB);frames.setRGB(512,0,0xFF00FF00);output.reset();ImageIO.write(frames,"png",output);
        var frame=TextureAtlas.decodeResource(output.toByteArray(),Optional.of("{\"animation\":{\"width\":512,\"height\":512,\"frames\":[1]}}"));assertEquals(512,frame.getWidth());assertEquals(512,frame.getHeight());assertEquals(0xFF00FF00,frame.getRGB(0,0));
        assertThrows(IOException.class,()->TextureAtlas.decodeResource(png(1025,128),Optional.empty()));
    }

    @Test void tracksSourceTextureEntriesAndExtractsBorderlessTilePixels() throws Exception {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xFF112233);
        image.setRGB(1, 0, 0xFF445566);
        image.setRGB(0, 1, 0xFF778899);
        image.setRGB(1, 1, 0xFFAABBCC);

        ResourceLocation stoneId = ResourceLocation.parse("minecraft:block/stone");
        var builder = new TextureAtlas.Builder();
        TextureAtlas.Tile tile = builder.add("stone_key", stoneId, image);
        TextureAtlas atlas = builder.build();

        assertEquals(1, atlas.entries().size());
        TextureAtlas.TileEntry entry = atlas.entry("stone_key").orElseThrow();
        assertEquals(stoneId, entry.sourceTexture());
        assertEquals(tile, entry.tile());
        assertEquals(entry, atlas.findEntry(tile).orElseThrow());
        assertEquals(entry, atlas.findEntryAtPixel(tile.x(), tile.y()).orElseThrow());
        assertTrue(atlas.findEntryAtPixel(tile.x() - 1, tile.y()).isEmpty(), "Extruded border pixel must not match");

        int[] extractedPixels = atlas.extractTilePixels(tile);
        assertArrayEquals(new int[]{0xFF112233, 0xFF445566, 0xFF778899, 0xFFAABBCC}, extractedPixels);

        BufferedImage extractedImg = atlas.extractTileImage(tile);
        assertEquals(2, extractedImg.getWidth());
        assertEquals(2, extractedImg.getHeight());
        assertEquals(0xFF112233, extractedImg.getRGB(0, 0));
        assertEquals(0xFFAABBCC, extractedImg.getRGB(1, 1));
    }

    @Test void spatialGridIndexFindsEntriesAcrossBucketBoundariesAndRejectsOutOfBounds() throws Exception {
        BufferedImage wide = new BufferedImage(32, 20, BufferedImage.TYPE_INT_ARGB);
        BufferedImage small = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        var builder = new TextureAtlas.Builder();
        TextureAtlas.Tile wideTile = builder.add("wide", ResourceLocation.parse("minecraft:block/wide"), wide);
        TextureAtlas.Tile smallTile = builder.add("small", ResourceLocation.parse("minecraft:block/small"), small);
        TextureAtlas atlas = builder.build();

        assertEquals("wide", atlas.findEntry(wideTile).orElseThrow().key());
        assertEquals("small", atlas.findEntry(smallTile).orElseThrow().key());

        // Crosses multiple 16px spatial buckets inside wideTile.
        assertEquals("wide", atlas.findEntryAtPixel(wideTile.x(), wideTile.y()).orElseThrow().key());
        assertEquals("wide", atlas.findEntryAtPixel(wideTile.x() + 17, wideTile.y() + 18).orElseThrow().key());
        assertEquals("wide", atlas.findEntryAtPixel(wideTile.x() + 31, wideTile.y() + 19).orElseThrow().key());
        assertEquals("small", atlas.findEntryAtPixel(smallTile.x() + 15, smallTile.y() + 15).orElseThrow().key());

        // Extruded border and out-of-bounds pixels return empty.
        assertTrue(atlas.findEntryAtPixel(wideTile.x() - 1, wideTile.y()).isEmpty());
        assertTrue(atlas.findEntryAtPixel(smallTile.x() + 16, smallTile.y()).isEmpty());
        assertTrue(atlas.findEntryAtPixel(-1, 0).isEmpty());
        assertTrue(atlas.findEntryAtPixel(0, -1).isEmpty());
        assertTrue(atlas.findEntryAtPixel(atlas.width(), 0).isEmpty());
        assertTrue(atlas.findEntryAtPixel(0, atlas.height()).isEmpty());
    }
    private static byte[] png(int w,int h) throws IOException {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB),"png",output);
        return output.toByteArray();
    }
}
