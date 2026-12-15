package com.enofir.tecnicos_app.sdk;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.View;
import android.widget.FrameLayout;

import androidx.appcompat.app.AppCompatActivity;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.ResultPoint;
import com.journeyapps.barcodescanner.BarcodeCallback;
import com.journeyapps.barcodescanner.BarcodeResult;
import com.journeyapps.barcodescanner.DecoratedBarcodeView;
import com.journeyapps.barcodescanner.DefaultDecoderFactory;
import com.journeyapps.barcodescanner.Size;

import com.enofir.tecnicos_app.core.SessionManager;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lector de QR (serie de batería). Separado de ScanActivity, que sigue siendo el
 * lector de código de barras (SN, chip): sólo decodifica QR y usa una mira
 * cuadrada (QrFrameOverlay) en lugar de la línea roja de ZXing.
 * Devuelve el texto leído en ScanActivity.EXTRA_RESULT, igual que el de barras.
 */
public class QrScanActivity extends AppCompatActivity {

    private DecoratedBarcodeView barcodeView;
    private final AtomicBoolean finished = new AtomicBoolean(false);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // Misma preferencia de orientación que el lector de barras
        SessionManager session = new SessionManager(this);
        String orientation = session.getScannerOrientation();
        int requestedOrientation = orientation.equals(SessionManager.SCANNER_LANDSCAPE)
                ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        setRequestedOrientation(requestedOrientation);

        super.onCreate(savedInstanceState);
        setContentView(com.enofir.tecnicos_app.R.layout.activity_scan_qr);

        barcodeView = findViewById(com.enofir.tecnicos_app.R.id.qr_scanner);

        // SOLO QR
        barcodeView.getBarcodeView().setDecoderFactory(
                new DefaultDecoderFactory(Collections.singletonList(BarcodeFormat.QR_CODE))
        );

        // Mira cuadrada centrada; el framing rect del BarcodeView coincide con el
        // cuadrado que dibuja el overlay (los dos se centran en la misma vista).
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int side = (int) (Math.min(dm.widthPixels, dm.heightPixels) * 0.6);
        barcodeView.getBarcodeView().setFramingRectSize(new Size(side, side));
        barcodeView.getViewFinder().setVisibility(View.GONE);
        FrameLayout root = findViewById(com.enofir.tecnicos_app.R.id.qr_root);
        root.addView(new QrFrameOverlay(this, side), new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        barcodeView.setStatusText("Apuntá al QR de la batería");

        // Decode continuo: apenas detecta, devuelve y cierra
        barcodeView.decodeContinuous(new BarcodeCallback() {
            @Override
            public void barcodeResult(BarcodeResult result) {
                if (result == null) return;

                String text = result.getText();
                if (text == null) return;

                text = text.trim();
                if (text.isEmpty()) return;

                if (!finished.compareAndSet(false, true)) return;

                Intent out = new Intent();
                out.putExtra(ScanActivity.EXTRA_RESULT, text);
                setResult(Activity.RESULT_OK, out);

                barcodeView.pause();
                finish();
            }

            @Override
            public void possibleResultPoints(List<ResultPoint> resultPoints) {
                // No usamos puntos intermedios; se deja vacío
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!finished.get()) {
            barcodeView.resume();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (barcodeView != null) {
            barcodeView.pause();
        }
    }
}
