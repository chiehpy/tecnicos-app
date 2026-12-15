package com.enofir.tecnicos_app.sdk;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.View;

/**
 * Mira para QR: oscurece todo menos un cuadrado central y marca sus esquinas.
 * Reemplaza a la mira de ZXing (la línea roja es para códigos de barra y la
 * 3.6.0 no permite ocultarla). El cuadrado coincide con el framing rect que
 * ScanActivity le fija al BarcodeView: los dos se centran en la misma vista.
 */
public class QrFrameOverlay extends View {

    private final Paint mask = new Paint();
    private final Paint corner = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int side;

    public QrFrameOverlay(Context context, int sidePx) {
        super(context);
        this.side = sidePx;
        mask.setColor(0x99000000);
        corner.setColor(0xFFFFFFFF);
        corner.setStyle(Paint.Style.STROKE);
        corner.setStrokeWidth(6 * context.getResources().getDisplayMetrics().density);
        corner.setStrokeCap(Paint.Cap.ROUND);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        int left = (w - side) / 2;
        int top = (h - side) / 2;
        Rect r = new Rect(left, top, left + side, top + side);

        canvas.drawRect(0, 0, w, r.top, mask);
        canvas.drawRect(0, r.bottom, w, h, mask);
        canvas.drawRect(0, r.top, r.left, r.bottom, mask);
        canvas.drawRect(r.right, r.top, w, r.bottom, mask);

        float len = side / 6f;
        // Superior izquierda, superior derecha, inferior izquierda, inferior derecha.
        canvas.drawLine(r.left, r.top, r.left + len, r.top, corner);
        canvas.drawLine(r.left, r.top, r.left, r.top + len, corner);
        canvas.drawLine(r.right, r.top, r.right - len, r.top, corner);
        canvas.drawLine(r.right, r.top, r.right, r.top + len, corner);
        canvas.drawLine(r.left, r.bottom, r.left + len, r.bottom, corner);
        canvas.drawLine(r.left, r.bottom, r.left, r.bottom - len, corner);
        canvas.drawLine(r.right, r.bottom, r.right - len, r.bottom, corner);
        canvas.drawLine(r.right, r.bottom, r.right, r.bottom - len, corner);
    }
}
