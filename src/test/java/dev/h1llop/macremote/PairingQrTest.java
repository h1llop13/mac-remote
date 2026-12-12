package dev.h1llop.macremote;

import org.junit.jupiter.api.Test;
import com.google.zxing.*;
import com.google.zxing.common.*;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;

class PairingQrTest {
    @Test void svgCanBeDecodedBackIntoTheExactLocalUrl() throws Exception {
        String url = "http://192.168.1.25:8765/#code=012345";
        String svg = new String(PairingQr.svg(url),StandardCharsets.UTF_8);
        var size = Pattern.compile("viewBox=\"0 0 (\\d+) (\\d+)\"").matcher(svg);
        assertTrue(size.find()); int width = Integer.parseInt(size.group(1)); int scale=6;
        int[] pixels = new int[width*scale*width*scale]; java.util.Arrays.fill(pixels,0xffffffff);
        var modules = Pattern.compile("M(\\d+) (\\d+)h1v1h-1z").matcher(svg);
        while (modules.find()) {
            int x = Integer.parseInt(modules.group(1))*scale, y = Integer.parseInt(modules.group(2))*scale;
            for (int dy=0;dy<scale;dy++) for (int dx=0;dx<scale;dx++) pixels[(y+dy)*width*scale+x+dx]=0xff000000;
        }
        var bitmap = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(width*scale,width*scale,pixels)));
        assertEquals(url,new MultiFormatReader().decode(bitmap).getText());
    }
}
