package com.paperjoin.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

final class PaperUi {
    static final int CANVAS = 0xfff6f3eb, PAPER = 0xfffffef9, SURFACE = 0xffeeeee5,
            LINE = 0xffcbd8d0, INK = 0xff192d2b, MUTED = 0xff526662, TEAL = 0xff13685c,
            MINT = 0xffd8ebe4, OCHER = 0xff8c522b, WARNING = 0xff884e21;

    private PaperUi() {}

    static int dp(Context context, float units) {
        return Math.round(units * context.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable shape(Context context, int color, int radius, int border) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(context, radius));
        if (border != Color.TRANSPARENT) d.setStroke(dp(context, 1), border);
        return d;
    }

    static TextView label(Context context, String text, float size, int color, boolean strong) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextSize(size);
        tv.setTextColor(color);
        tv.setTypeface(Typeface.create(strong ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return tv;
    }

    static Drawable icon(Context context, int resource, int color, int size) {
        Drawable d = context.getDrawable(resource);
        if (d != null) {
            d = d.mutate();
            d.setTint(color);
            d.setBounds(0, 0, dp(context, size), dp(context, size));
        }
        return d;
    }

    static void captionIcon(Button b, int resource, int color, boolean above) {
        Drawable d = icon(b.getContext(), resource, color, 19);
        ((PaperButton) b).setGlyph(d, above);
    }

    static Button button(Context context, String text, boolean primary, View.OnClickListener click) {
        Button b = new PaperButton(context);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(primary ? Color.WHITE : INK);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setMinHeight(0); b.setMinimumHeight(0); b.setMinWidth(0); b.setMinimumWidth(0);
        b.setPadding(dp(context, 8), 0, dp(context, 8), 0);
        b.setGravity(Gravity.CENTER);
        b.setStateListAnimator(null);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2413685c),
                shape(context, primary ? TEAL : PAPER, 12, primary ? TEAL : LINE), null));
        b.setOnClickListener(click);
        return b;
    }

    static Button iconButton(Context context, int resource, String description, View.OnClickListener click) {
        Button b = button(context, "", false, click);
        b.setContentDescription(description);
        b.setPadding(dp(context, 10), dp(context, 10), dp(context, 10), dp(context, 10));
        ((PaperButton) b).setGlyph(icon(context, resource, TEAL, 21), false);
        b.setGravity(Gravity.CENTER);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2913685c), shape(context, Color.TRANSPARENT, 10, Color.TRANSPARENT),
                shape(context, Color.WHITE, 10, Color.TRANSPARENT)));
        return b;
    }

    static AlertDialog.Builder dialog(Activity owner, String title, int glyph, boolean warning) {
        LinearLayout header = new LinearLayout(owner);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(owner, 22), dp(owner, 20), dp(owner, 20), dp(owner, 5));
        ImageView icon = new ImageView(owner);
        icon.setImageDrawable(icon(owner, glyph, warning ? WARNING : TEAL, 24));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(icon, new LinearLayout.LayoutParams(dp(owner, 25), dp(owner, 25)));
        TextView copy = label(owner, title, 19, INK, true);
        copy.setPadding(dp(owner, 10), 0, 0, 0);
        header.addView(copy, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return new AlertDialog.Builder(owner).setCustomTitle(header);
    }

    static void show(AlertDialog alert) {
        alert.show();
        Context context = alert.getContext();
        Window window = alert.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(shape(context, PAPER, 19, LINE));
            int width = context.getResources().getDisplayMetrics().widthPixels;
            window.setLayout(Math.min(width - dp(context, 28), dp(context, 445)), -2);
        }
        Button yes = alert.getButton(AlertDialog.BUTTON_POSITIVE);
        Button no = alert.getButton(AlertDialog.BUTTON_NEGATIVE);
        Button neutral = alert.getButton(AlertDialog.BUTTON_NEUTRAL);
        for (Button b : new Button[]{yes, no, neutral}) {
            if (b == null) continue;
            b.setAllCaps(false);
            b.setTextColor(b == yes ? Color.WHITE : TEAL);
            b.setMinHeight(dp(context, 48));
            b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x1513685c),
                    shape(context, b == yes ? TEAL : PAPER, 11, b == yes ? TEAL : LINE), null));
        }
    }

    static void show(AlertDialog.Builder builder) { show(builder.create()); }

    private static final class PaperButton extends Button {
        private Drawable glyph;
        private boolean above;

        PaperButton(Context context) { super(context); }

        void setGlyph(Drawable glyph, boolean above) {
            this.glyph = glyph;
            this.above = above && getText().length() != 0;
            setCompoundDrawablePadding(dp(getContext(), 3));
            setCompoundDrawables(null, this.above ? glyph : null, null, null);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (glyph == null || above) {
                super.onDraw(canvas);
                return;
            }
            int width = glyph.getBounds().width(), height = glyph.getBounds().height();
            float textWidth = getPaint().measureText(getText().toString());
            float gap = textWidth == 0 ? 0 : dp(getContext(), 6);
            float space = width + gap + textWidth;
            // Keep every control readable at large Android font scales, even without decoration.
            if (textWidth > 0 && space > getWidth() - getPaddingLeft() - getPaddingRight()) {
                super.onDraw(canvas);
                return;
            }
            canvas.save();
            canvas.translate((getWidth() - space) / 2f, (getHeight() - height) / 2f);
            glyph.draw(canvas);
            canvas.restore();
            canvas.save();
            canvas.translate((width + gap) / 2f, 0);
            super.onDraw(canvas);
            canvas.restore();
        }
    }
}
