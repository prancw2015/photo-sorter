package com.photosorter.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.TextView;

/**
 * Styling helpers for crisp Material-inspired cards, pills, and ripples
 * without pulling in external UI dependencies.
 */
public final class UiHelper {

    private UiHelper() {}

    public static int dp(Context ctx, float dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics()));
    }

    public static GradientDrawable roundRect(int fillColor, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fillColor);
        d.setCornerRadius(radiusPx);
        return d;
    }

    public static GradientDrawable roundRectBorder(int fillColor, int strokeColor, int strokePx, float radiusPx) {
        GradientDrawable d = roundRect(fillColor, radiusPx);
        d.setStroke(strokePx, strokeColor);
        return d;
    }

    public static RippleDrawable rippleRoundRect(int fillColor, int rippleColor, float radiusPx) {
        GradientDrawable content = roundRect(fillColor, radiusPx);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, content);
    }

    public static RippleDrawable rippleRoundRectBorder(int fillColor, int strokeColor, int strokePx, int rippleColor, float radiusPx) {
        GradientDrawable content = roundRectBorder(fillColor, strokeColor, strokePx, radiusPx);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, content);
    }

    public static TextView makePill(Context ctx, String text, int bgColor, int textColor, float textSp) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(ctx, 10), dp(ctx, 4), dp(ctx, 10), dp(ctx, 4));
        tv.setBackground(roundRect(bgColor, dp(ctx, 99)));
        return tv;
    }

    public static TextView makeText(Context ctx, String text, int color, float sp, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    public static int withAlpha(int color, int alpha0to255) {
        return Color.argb(alpha0to255, Color.red(color), Color.green(color), Color.blue(color));
    }

    public static android.widget.ImageView makeIcon(Context ctx, int resId, int tintColor, float sizeDp) {
        android.widget.ImageView iv = new android.widget.ImageView(ctx);
        iv.setImageResource(resId);
        iv.setColorFilter(tintColor);
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        int s = dp(ctx, sizeDp);
        iv.setLayoutParams(new android.widget.LinearLayout.LayoutParams(s, s));
        return iv;
    }

    public static android.widget.ImageView makeIconButton(Context ctx, int resId, int iconColor, int bgColor, float sizeDp, android.view.View.OnClickListener onClick) {
        android.widget.ImageView iv = new android.widget.ImageView(ctx);
        iv.setImageResource(resId);
        iv.setColorFilter(iconColor);
        int p = dp(ctx, 8);
        iv.setPadding(p, p, p, p);
        iv.setBackground(rippleRoundRect(bgColor, withAlpha(iconColor, 50), dp(ctx, 12)));
        int s = dp(ctx, sizeDp);
        iv.setLayoutParams(new android.widget.LinearLayout.LayoutParams(s, s));
        iv.setOnClickListener(onClick);
        return iv;
    }
}
