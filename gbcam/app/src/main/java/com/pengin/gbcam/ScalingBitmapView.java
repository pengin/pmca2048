package com.pengin.gbcam;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.util.AttributeSet;
import android.widget.ImageView;
import com.github.ma1co.openmemories.framework.DisplayManager;

/** ImageView that compensates for the camera framebuffer/panel aspect difference (as in PMCADemo). */
public class ScalingBitmapView extends ImageView {

    protected class ScaledBitmapDrawable extends BitmapDrawable {
        private float xScale;

        public ScaledBitmapDrawable(Bitmap bitmap, float xScale) {
            super(bitmap);
            this.xScale = xScale;
        }

        @Override
        public int getIntrinsicWidth() {
            return Math.round(super.getIntrinsicWidth() * xScale);
        }
    }

    private Bitmap bitmap;
    private boolean scaled = true;

    public void setScaled(boolean scaled) {
        this.scaled = scaled;
        update();
    }

    public ScalingBitmapView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    public void setImageBitmap(Bitmap bitmap) {
        this.bitmap = bitmap;
        update();
    }

    public void update() {
        if (bitmap == null)
            return;
        if (!scaled) {
            // Diagnostic mode: draw at native 160x144 size (no scaling cost).
            setScaleType(ImageView.ScaleType.CENTER);
            setImageDrawable(new BitmapDrawable(bitmap));
            return;
        }
        setScaleType(ImageView.ScaleType.FIT_CENTER);
        DisplayManager displayManager = DisplayManager.create(getContext());
        float displayAspect = displayManager.getActiveDisplayInfo().aspectRatio;
        float frameBufferAspect = displayManager.getFrameBufferInfo().aspectRatio;
        displayManager.release();
        setImageDrawable(new ScaledBitmapDrawable(bitmap, frameBufferAspect / displayAspect));
    }
}
