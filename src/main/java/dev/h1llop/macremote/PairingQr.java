package dev.h1llop.macremote;

import com.google.zxing.*;
import com.google.zxing.qrcode.QRCodeWriter;
import java.nio.charset.StandardCharsets;

final class PairingQr {
    private PairingQr() { }
    static byte[] svg(String url) {
        try {
            var matrix = new QRCodeWriter().encode(url,BarcodeFormat.QR_CODE,0,0);
            StringBuilder svg = new StringBuilder("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ")
                    .append(matrix.getWidth()).append(' ').append(matrix.getHeight())
                    .append("\" shape-rendering=\"crispEdges\"><path fill=\"white\" d=\"M0 0h")
                    .append(matrix.getWidth()).append('v').append(matrix.getHeight()).append("H0z\"/><path fill=\"black\" d=\"");
            for (int y=0;y<matrix.getHeight();y++) for (int x=0;x<matrix.getWidth();x++)
                if (matrix.get(x,y)) svg.append('M').append(x).append(' ').append(y).append("h1v1h-1z");
            return svg.append("\"/></svg>").toString().getBytes(StandardCharsets.UTF_8);
        } catch (WriterException e) { throw new IllegalArgumentException("Не удалось создать QR-код",e); }
    }
}
