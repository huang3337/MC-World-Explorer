package com.mcworldexplorer.voxel.resource;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Nearest-filtered static PNG atlas, with a one-pixel extruded border per tile. */
public final class TextureAtlas {
    public static final int MAX_IMAGE_SIZE = 1024;
    public static final int MAX_SIZE = 4096;
    public static final int MAX_TILES = 2048;
    private static final int GRID_SHIFT = 4;
    private final int width, height, tileCount;
    private final int gridWidth;
    private final int[] pixels;
    private final List<TileEntry> entries;
    private final Map<String, TileEntry> entriesByKey;
    private final Map<Tile, TileEntry> entriesByTile;
    private final TileEntry[][] pixelBuckets;

    private TextureAtlas(int width, int height, int tileCount, int[] pixels, List<TileEntry> entries) {
        this.width = width;
        this.height = height;
        this.tileCount = tileCount;
        this.pixels = pixels;
        this.entries = List.copyOf(entries);
        Map<String, TileEntry> byKey = new LinkedHashMap<>(this.entries.size());
        Map<Tile, TileEntry> byTile = new LinkedHashMap<>(this.entries.size());
        for (TileEntry entry : this.entries) {
            byKey.put(entry.key(), entry);
            byTile.putIfAbsent(entry.tile(), entry);
        }
        this.entriesByKey = Map.copyOf(byKey);
        this.entriesByTile = Map.copyOf(byTile);
        this.gridWidth = (width + ((1 << GRID_SHIFT) - 1)) >>> GRID_SHIFT;
        int gridHeight = (height + ((1 << GRID_SHIFT) - 1)) >>> GRID_SHIFT;
        @SuppressWarnings("unchecked")
        java.util.ArrayList<TileEntry>[] buckets = new java.util.ArrayList[this.gridWidth * gridHeight];
        for (TileEntry entry : this.entries) {
            Tile tile = entry.tile();
            if (tile.width() < 1 || tile.height() < 1) {
                continue;
            }
            int gx0 = Math.max(0, tile.x() >>> GRID_SHIFT);
            int gy0 = Math.max(0, tile.y() >>> GRID_SHIFT);
            int gx1 = Math.min(this.gridWidth - 1, (tile.x() + tile.width() - 1) >>> GRID_SHIFT);
            int gy1 = Math.min(gridHeight - 1, (tile.y() + tile.height() - 1) >>> GRID_SHIFT);
            for (int gy = gy0; gy <= gy1; gy++) {
                int rowOffset = gy * this.gridWidth;
                for (int gx = gx0; gx <= gx1; gx++) {
                    int idx = rowOffset + gx;
                    if (buckets[idx] == null) {
                        buckets[idx] = new java.util.ArrayList<>(2);
                    }
                    buckets[idx].add(entry);
                }
            }
        }
        this.pixelBuckets = new TileEntry[buckets.length][];
        for (int i = 0; i < buckets.length; i++) {
            if (buckets[i] != null) {
                this.pixelBuckets[i] = buckets[i].toArray(TileEntry[]::new);
            }
        }
    }
    public int width() { return width; }
    public int height() { return height; }
    public int tileCount() { return tileCount; }
    public int[] pixels() { return pixels.clone(); }
    public long estimatedBytes() { return (long) pixels.length * Integer.BYTES; }
    public record Tile(int x, int y, int width, int height) { }

    /**
     * Metadata associating an atlas {@link Tile} with its deduplication key and optional source texture ID.
     */
    public record TileEntry(String key, ResourceLocation sourceTexture, Tile tile) {
        public TileEntry {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(tile, "tile");
        }
    }

    public List<TileEntry> entries() {
        return entries;
    }

    public Optional<TileEntry> entry(String key) {
        Objects.requireNonNull(key, "key");
        return Optional.ofNullable(entriesByKey.get(key));
    }

    public Optional<TileEntry> findEntry(Tile tile) {
        Objects.requireNonNull(tile, "tile");
        return Optional.ofNullable(entriesByTile.get(tile));
    }

    public Optional<TileEntry> findEntryAtPixel(int pixelX, int pixelY) {
        if (pixelX < 0 || pixelY < 0 || pixelX >= width || pixelY >= height) {
            return Optional.empty();
        }
        int bucketIdx = (pixelY >>> GRID_SHIFT) * gridWidth + (pixelX >>> GRID_SHIFT);
        TileEntry[] bucket = pixelBuckets[bucketIdx];
        if (bucket == null) {
            return Optional.empty();
        }
        for (TileEntry entry : bucket) {
            Tile tile = entry.tile();
            if (pixelX >= tile.x() && pixelX < tile.x() + tile.width()
                    && pixelY >= tile.y() && pixelY < tile.y() + tile.height()) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    /**
     * Extracts raw ARGB pixels for {@code tile} excluding its 1-pixel extruded border.
     */
    public int[] extractTilePixels(Tile tile) {
        Objects.requireNonNull(tile, "tile");
        if (tile.width() < 1 || tile.height() < 1
                || tile.x() < 0 || tile.y() < 0
                || tile.x() + tile.width() > width
                || tile.y() + tile.height() > height) {
            throw new IllegalArgumentException("Tile out of atlas bounds: " + tile + " for " + width + "x" + height);
        }
        int[] result = new int[tile.width() * tile.height()];
        for (int row = 0; row < tile.height(); row++) {
            System.arraycopy(pixels, (tile.y() + row) * width + tile.x(), result, row * tile.width(), tile.width());
        }
        return result;
    }

    /**
     * Extracts an independent {@link BufferedImage} ({@code TYPE_INT_ARGB}) for {@code tile}
     * without its 1-pixel extruded border.
     */
    public BufferedImage extractTileImage(Tile tile) {
        int[] tilePixels = extractTilePixels(tile);
        BufferedImage image = new BufferedImage(tile.width(), tile.height(), BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, tile.width(), tile.height(), tilePixels, 0, tile.width());
        return image;
    }

    public static BufferedImage decode(byte[] png) throws IOException {return decode(png,true);}
    public static BufferedImage decode(byte[] png,boolean animationStrip) throws IOException {
        byte[] signature = {(byte)137,80,78,71,13,10,26,10};
        if (png.length < 33 || !Arrays.equals(signature, Arrays.copyOf(png, 8)))
            throw new IOException("纹理不是有效 PNG");
        ImageReader reader = ImageIO.getImageReadersByFormatName("png").next();
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(png))) {
            reader.setInput(input, true, true);
            int w = reader.getWidth(0), h = reader.getHeight(0);
            if (w < 1 || w > MAX_IMAGE_SIZE || h < 1 || (long)w*h>16_777_216 || (animationStrip ? h < w || h % w != 0 || h / w > 256 : h > MAX_IMAGE_SIZE))
                throw new IOException("纹理须为不超过 "+MAX_IMAGE_SIZE+" 像素的方形或有界纵向动画帧条");
            var parameters=reader.getDefaultReadParam();
            parameters.setSourceRegion(new java.awt.Rectangle(0,0,w,animationStrip?w:h));
            return spritePixels(reader.read(0,parameters)); // Static preview uses frame zero, not animation playback.
        } finally { reader.dispose(); }
    }

    /** Rectangular static sprites keep their aspect; animation dimensions come from metadata. */
    public static BufferedImage decodeResource(byte[] png,java.util.Optional<String> metadata) throws IOException {
        if(metadata.isEmpty())return decode(png,false);
        com.google.gson.JsonObject root;
        try(var json=new com.google.gson.stream.JsonReader(new java.io.StringReader(metadata.orElseThrow()))) {
            json.setStrictness(com.google.gson.Strictness.STRICT);json.setNestingLimit(16);
            root=com.google.gson.JsonParser.parseReader(json).getAsJsonObject();
            if(json.peek()!=com.google.gson.stream.JsonToken.END_DOCUMENT)throw new IOException("纹理元数据尾随内容");
        }catch(RuntimeException invalid){throw new IOException("纹理元数据无效",invalid);}
        if(!root.has("animation"))return decode(png,false);
        byte[] signature={(byte)137,80,78,71,13,10,26,10};
        if(png.length<33||!Arrays.equals(signature,Arrays.copyOf(png,8)))throw new IOException("纹理不是有效 PNG");
        ImageReader reader=ImageIO.getImageReadersByFormatName("png").next();
        try(var input=new MemoryCacheImageInputStream(new ByteArrayInputStream(png))) {
            reader.setInput(input,true,true);int width=reader.getWidth(0),height=reader.getHeight(0);
            if(width<1||height<1||width>65536||height>65536||(long)width*height>16_777_216)throw new IOException("动画画布超过解码预算");
            var animation=root.getAsJsonObject("animation");
            int fw=animation.has("width")?positive(animation.get("width")):animation.has("height")?width:Math.min(width,height);
            int fh=animation.has("height")?positive(animation.get("height")):animation.has("width")?height:Math.min(width,height);
            if(fw>MAX_IMAGE_SIZE||fh>MAX_IMAGE_SIZE||width%fw!=0||height%fh!=0)throw new IOException("动画帧尺寸无效或超过 "+MAX_IMAGE_SIZE+" 像素");
            if(animation.has("frametime"))positive(animation.get("frametime"));
            int frame=0;
            if(animation.has("frames")) {
                var frames=animation.getAsJsonArray("frames");if(frames.size()>1024)throw new IOException("动画帧列表超过 1024 项");
                for(int i=0;i<frames.size();i++) {
                    var item=frames.get(i);int index;
                    if(item.isJsonObject()){var entry=item.getAsJsonObject();index=nonnegative(entry.get("index"));if(entry.has("time"))positive(entry.get("time"));}
                    else index=nonnegative(item);
                    if(index>=(width/fw)*(height/fh))throw new IOException("动画帧索引越界");if(i==0)frame=index;
                }
            }
            var parameters=reader.getDefaultReadParam();parameters.setSourceRegion(new java.awt.Rectangle((frame%(width/fw))*fw,(frame/(width/fw))*fh,fw,fh));
            return spritePixels(reader.read(0,parameters));
        }catch(RuntimeException invalid){throw new IOException("动画元数据无效",invalid);}finally{reader.dispose();}
    }
    // World sprites use the stored gray byte in each RGB channel. Java's gray ColorSpace
    // instead performs a linear-to-sRGB conversion when getRGB is called on a gray image.
    private static BufferedImage spritePixels(BufferedImage image) {
        var model=image.getColorModel();
        if (model.getColorSpace().getType()!=java.awt.color.ColorSpace.TYPE_GRAY) return image;
        var raster=image.getRaster();
        var output=new BufferedImage(image.getWidth(),image.getHeight(),BufferedImage.TYPE_INT_ARGB);
        int[] pixels=((java.awt.image.DataBufferInt)output.getRaster().getDataBuffer()).getData();
        int grayBits=raster.getSampleModel().getSampleSize(0);
        int alphaBits=model.hasAlpha()?raster.getSampleModel().getSampleSize(1):0;
        for(int y=0;y<image.getHeight();y++) for(int x=0;x<image.getWidth();x++) {
            int gray=toByte(raster.getSample(x,y,0),grayBits);
            int alpha=alphaBits==0?255:toByte(raster.getSample(x,y,1),alphaBits);
            pixels[y*image.getWidth()+x]=(alpha<<24)|(gray*0x010101);
        }
        return output;
    }

    private static int toByte(int channel,int bits) {
        return bits>=8 ? channel >>> (bits-8) : channel*255/((1<<bits)-1);
    }

    private static int nonnegative(com.google.gson.JsonElement value)throws IOException {
        try{if(value==null||!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isNumber())throw new IllegalArgumentException();int result=value.getAsBigDecimal().intValueExact();if(result<0)throw new IllegalArgumentException();return result;}
        catch(RuntimeException invalid){throw new IOException("动画索引或尺寸必须为有界整数",invalid);}
    }
    private static int positive(com.google.gson.JsonElement value)throws IOException {int result=nonnegative(value);if(result==0)throw new IOException("动画尺寸和帧时间须为正数");return result;}

    public static final class Builder {
        private final int[][] rows = new int[MAX_SIZE][];
        private final Map<String, Tile> tiles = new LinkedHashMap<>();
        private final Map<String, TileEntry> entries = new LinkedHashMap<>();
        private int x, y, rowHeight;

        public Tile add(String key, BufferedImage image) throws IOException {
            return add(key, null, image);
        }

        public Tile add(String key, ResourceLocation sourceTexture, BufferedImage image) throws IOException {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(image, "image");
            Tile existing = tiles.get(key);
            if (existing != null) return existing;
            int w = image.getWidth(), h = image.getHeight();
            if (w < 1 || h < 1 || w > MAX_IMAGE_SIZE || h > MAX_IMAGE_SIZE || tiles.size() >= MAX_TILES)
                throw new IOException("纹理图集单项尺寸或数量超限");
            if (x + w + 2 > MAX_SIZE) { x = 0; y += rowHeight; rowHeight = 0; }
            if (y + h + 2 > MAX_SIZE) throw new IOException("纹理图集超过 " + MAX_SIZE + "×" + MAX_SIZE + " 容量");
            Tile tile = new Tile(x + 1, y + 1, w, h);
            int[] pixels=new int[w];
            for (int py=-1;py<=h;py++) {
                int iy=y+py+1;
                if (rows[iy]==null) rows[iy]=new int[MAX_SIZE];
                image.getRGB(0,Math.clamp(py,0,h-1),w,1,pixels,0,w);
                System.arraycopy(pixels,0,rows[iy],x+1,w);
                rows[iy][x]=pixels[0];
                rows[iy][x+w+1]=pixels[w-1];
            }
            tiles.put(key, tile);
            entries.put(key, new TileEntry(key, sourceTexture, tile));
            x += w + 2; rowHeight = Math.max(rowHeight, h + 2);
            return tile;
        }
        public TextureAtlas build() {
            int height = 1;
            while (height < y + rowHeight) height *= 2;
            int[] snapshot=new int[MAX_SIZE*height];
            for(int row=0;row<height;row++)
                if(rows[row]!=null) System.arraycopy(rows[row],0,snapshot,row*MAX_SIZE,MAX_SIZE);
            return new TextureAtlas(MAX_SIZE,height,tiles.size(),snapshot,List.copyOf(entries.values()));
        }
    }
}
