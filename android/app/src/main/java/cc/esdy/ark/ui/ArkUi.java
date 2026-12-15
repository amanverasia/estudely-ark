package cc.esdy.ark.ui;

import cc.esdy.ark.ModuleCatalog;
import cc.esdy.ark.R;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Picture;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.Locale;

/** Native presentation primitives shared by the library, readers and tools. */
public final class ArkUi {
    public final Context context;
    public final boolean dark;
    public final int paper, ink, blue, muted, line, card, soft;
    private final float density;

    public ArkUi(Context context) {
        this.context = context;
        density = context.getResources().getDisplayMetrics().density;
        dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        paper = context.getColor(R.color.paper);
        ink = context.getColor(R.color.ink);
        blue = context.getColor(R.color.accent);
        muted = context.getColor(R.color.muted);
        line = context.getColor(R.color.line);
        card = context.getColor(R.color.card);
        soft = context.getColor(R.color.wash);
    }

    public int dp(float value) { return Math.round(value * density); }
    private float sp(float value) { return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, context.getResources().getDisplayMetrics()); }

    public LinearLayout column() {
        LinearLayout result = new LinearLayout(context);
        result.setOrientation(LinearLayout.VERTICAL);
        return result;
    }

    public LinearLayout row() {
        LinearLayout result = new LinearLayout(context);
        result.setOrientation(LinearLayout.HORIZONTAL);
        result.setGravity(Gravity.CENTER_VERTICAL);
        return result;
    }

    public TextView text(String value, float size, int color, boolean bold) {
        TextView result = new TextView(context);
        result.setText(value);
        result.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        result.setTextColor(color);
        result.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        result.setIncludeFontPadding(false);
        result.setLineSpacing(dp(2), 1f);
        return result;
    }

    public TextView heading(String value, float size) {
        TextView title = text(value, size, ink, true);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        return title;
    }

    /** One action and one spoken label, even when the visual row contains several text views. */
    public static void group(ViewGroup row, String label) {
        row.setContentDescription(label);
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        if (Build.VERSION.SDK_INT >= 28) row.setScreenReaderFocusable(true);
        for (int i = 0; i < row.getChildCount(); i++)
            row.getChildAt(i).setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    public GradientDrawable bg(int color, float radiusDp) {
        GradientDrawable result = new GradientDrawable();
        result.setColor(color);
        result.setCornerRadius(dp(radiusDp));
        return result;
    }

    public GradientDrawable bg(int color, float radiusDp, int strokeColor) {
        GradientDrawable result = bg(color, radiusDp);
        result.setStroke(dp(1), strokeColor);
        return result;
    }

    /** A sized icon. Its containing button supplies the spoken label and touch target. */
    public View icon(String name, int color, float sizeDp) {
        Icon result = new Icon(context, name, color);
        result.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        result.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return result;
    }

    public FrameLayout iconButton(String name, String description, View.OnClickListener listener) {
        return iconButton(name, description, blue, card, listener);
    }

    public FrameLayout iconButton(String name, String description, int tint, int background, View.OnClickListener listener) {
        FrameLayout result = new FrameLayout(context);
        result.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        result.setMinimumHeight(dp(48));
        result.setMinimumWidth(dp(48));
        result.setContentDescription(description);
        result.setBackground(ripple(background, 24));
        View glyph = icon(name, tint, 22);
        result.addView(glyph, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        action(result, listener);
        return result;
    }

    public TextView button(String value, boolean primary, View.OnClickListener listener) {
        TextView result = text(value, 14, primary ? (dark ? 0xff142415 : Color.WHITE) : blue, true);
        result.setGravity(Gravity.CENTER);
        result.setPadding(dp(16), dp(12), dp(16), dp(12));
        clickable(result, primary ? blue : card, 12, listener);
        return result;
    }

    public RippleDrawable ripple(int color, float radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x32cefb7a : 0x22224fdf), bg(color, radiusDp), bg(Color.WHITE, radiusDp));
    }

    public void clickable(View view, int color, float radiusDp, View.OnClickListener listener) {
        view.setBackground(ripple(color, radiusDp));
        action(view, listener);
    }

    private void action(View view, View.OnClickListener listener) {
        view.setMinimumWidth(Math.max(dp(48), view.getMinimumWidth()));
        view.setMinimumHeight(Math.max(dp(48), view.getMinimumHeight()));
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            text.setMinHeight(Math.max(dp(48), text.getMinHeight()));
            text.setMinWidth(Math.max(dp(48), text.getMinWidth()));
        }
        view.setFocusable(true);
        view.setOnClickListener(listener);
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo node) {
                super.onInitializeAccessibilityNodeInfo(host, node);
                node.setClassName(android.widget.Button.class.getName());
            }
        });
    }

    public View divider() {
        View result = new View(context);
        result.setBackgroundColor(line);
        result.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        result.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return result;
    }

    public View space(float sizeDp) {
        View result = new View(context);
        result.setLayoutParams(new LinearLayout.LayoutParams(1, dp(sizeDp)));
        result.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return result;
    }

    public static void edgeToEdge(View root) {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            }
            // Android 8-10: the same system-bar insets through the older API.
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
    }

    public static String gb(long bytes) {
        Locale locale = Locale.getDefault();
        if (bytes >= 1_000_000_000) return String.format(locale, "%.1f GB", bytes / 1e9);
        if (bytes >= 1_000_000 || bytes == 0) return String.format(locale, "%.0f MB", bytes / 1e6);
        if (bytes >= 1_000) return String.format(locale, "%.0f KB", bytes / 1e3);
        return String.format(locale, "%d B", bytes);
    }

    public LinearLayout simpleRow(String icon, String title, String detail) {
        LinearLayout row = row(); row.setPadding(dp(13), dp(13), dp(13), dp(13));
        row.addView(icon(icon, blue, 22));
        LinearLayout copy = column(); copy.setPaddingRelative(dp(11), 0, dp(8), 0);
        copy.addView(text(title, 13, ink, true)); add(copy, text(detail, 11, muted, false), 5);
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1)); return row;
    }

    public ProgressBar progressBar(String label) {
        ProgressBar bar = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        bar.setContentDescription(label);
        bar.setMax(100);
        bar.setProgressTintList(ColorStateList.valueOf(blue));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(line));
        return bar;
    }

    public void add(LinearLayout parent, View child, float top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top);
        parent.addView(child, p);
    }

    /** Use alongside edgeToEdge(root), which owns system-bar insets. */
    @SuppressWarnings("deprecation")
    public void applyWindow(Activity activity) {
        activity.getWindow().setStatusBarColor(paper);
        activity.getWindow().setNavigationBarColor(paper);
        int flags = activity.getWindow().getDecorView().getSystemUiVisibility();
        if (dark) flags &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        else flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        activity.getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    public String iconName(ModuleCatalog.Module module) {
        if (module.isBook()) return module.id.endsWith(".pdf") ? "pdf" : "book";
        String id = module.id.toLowerCase(java.util.Locale.ROOT);
        if (id.contains("food")) return "leaf";
        if (id.contains("computing")) return "code";
        if (id.contains("health")) return "health";
        if (id.contains("map")) return "map";
        if (id.contains("repair") || id.contains("ifixit")) return "repair";
        if (id.contains("energy")) return "sun";
        return "book";
    }

    public String shortTitle(ModuleCatalog.Module module) {
        if (module.isBook()) return module.title(context);
        String id = module.id.toLowerCase(java.util.Locale.ROOT);
        if (id.contains("food")) return context.getString(R.string.short_food);
        if (id.contains("computing")) return context.getString(R.string.short_computing);
        if (id.contains("health")) return context.getString(R.string.short_health);
        if (id.contains("repair") && !id.contains("ifixit")) return context.getString(R.string.short_repair);
        return module.title(context);
    }

    /** Only the book cover; the caller adds live readiness and size metadata below it. */
    public View cover(ModuleCatalog.Module module, View.OnClickListener listener) {
        BookCover result = new BookCover(module);
        result.setMinimumHeight(dp(module.isBook() ? 148 : 205));
        result.setFocusable(true);
        result.setClickable(true);
        result.setContentDescription(module.isBook() ? context.getString(R.string.open_book, shortTitle(module), gb(module.bytes))
                : context.getString(R.string.subject_open, shortTitle(module)));
        result.setForeground(new RippleDrawable(ColorStateList.valueOf(0x253855b6), null, bg(Color.WHITE, 12)));
        action(result, listener);
        return result;
    }

    private final class BookCover extends View {
        private final ModuleCatalog.Module module;
        private final Picture artwork = new Picture();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final int background, foreground, spine;
        private final String title;

        BookCover(ModuleCatalog.Module module) {
            super(ArkUi.this.context);
            this.module = module;
            String id = module.id.toLowerCase(java.util.Locale.ROOT);
            if (module.isBook()) {
                title = module.title(context);
                switch (Math.floorMod(id.hashCode(), 3)) {
                    case 0: background = 0xff284e42; foreground = 0xfff7f3d4; spine = 0xff95b783; break;
                    case 1: background = 0xffffcb71; foreground = 0xff382f28; spine = 0xffb67535; break;
                    default: background = 0xff395282; foreground = 0xfffff3d8; spine = 0xff92b0dc;
                }
                return;
            }
            if (id.contains("computing")) { background = 0xff344985; foreground = 0xfff9faff; spine = 0xff203465; title = context.getString(R.string.cover_computing); }
            else if (id.contains("food")) { background = 0xffe8e0f0; foreground = 0xff4a3b60; spine = 0xffc5b7d2; title = context.getString(R.string.cover_food); }
            else if (id.contains("health")) { background = 0xfff0dfe9; foreground = 0xff6c4058; spine = 0xffc59aad; title = context.getString(R.string.cover_health); }
            else if (id.contains("repair") || id.contains("ifixit")) { background = 0xfff4e4bc; foreground = 0xff6a522b; spine = 0xffd1b577; title = id.contains("ifixit") ? context.getString(R.string.cover_ifixit) : context.getString(R.string.cover_repair); }
            else if (id.contains("map")) { background = 0xffd9e6e8; foreground = 0xff365365; spine = 0xff9fbcc4; title = context.getString(R.string.cover_map); }
            else if (id.contains("education")) { background = 0xffdfead9; foreground = 0xff42633e; spine = 0xffaac39d; title = context.getString(R.string.cover_education); }
            else if (id.contains("energy")) { background = 0xffeddcbd; foreground = 0xff6b5834; spine = 0xffc9ad75; title = context.getString(R.string.cover_energy); }
            else { background = 0xffdfe5f4; foreground = 0xff34466d; spine = 0xffa3b2d5; title = context.getString(R.string.cover_general); }
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            float fontScale = context.getResources().getConfiguration().fontScale;
            int desiredHeight = dp((module.isBook() ? 148 : 205) * Math.max(1f, Math.min(fontScale, 2f)));
            setMeasuredDimension(resolveSize(dp(145), widthMeasureSpec), resolveSize(desiredHeight, heightMeasureSpec));
        }

        // A cover is immutable until resized. Keep the vector drawing (including the title layout
        // and icon paths) separate from the animated foreground ripple.
        @Override protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
            super.onSizeChanged(w, h, oldWidth, oldHeight);
            if (w <= 0 || h <= 0) return;
            Canvas canvas = artwork.beginRecording(w, h);
            try { drawCover(canvas); } finally { artwork.endRecording(); }
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.drawPicture(artwork);
        }

        private void drawCover(Canvas canvas) {
            boolean compact = module.isBook();
            float w = getWidth(), h = getHeight(), radius = dp(compact ? 7 : 12);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(background);
            canvas.drawRoundRect(0, 0, w, h, radius, radius, paint);
            // A squared binding edge and a fine inner crease make these feel like books, not generic cards.
            canvas.drawRect(0, 0, dp(12), h, paint);
            paint.setColor(spine);
            canvas.drawRoundRect(0, 0, dp(5), h, dp(2), dp(2), paint);
            paint.setColor(0x50ffffff);
            canvas.drawRect(dp(9), 0, dp(9.6f), h, paint);

            canvas.save();
            Path clip = new Path();
            clip.addRoundRect(new RectF(0, 0, w, h), radius, radius, Path.Direction.CW);
            canvas.clipPath(clip);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(.7f));
            paint.setColor(module.id.toLowerCase(java.util.Locale.ROOT).contains("computing") ? 0xff7b91c4 : spine);
            float orbit = dp(68), cx = w + dp(15), cy = h * .52f;
            canvas.drawCircle(cx, cy, orbit, paint);
            canvas.drawCircle(cx, cy, orbit - dp(13), paint);
            canvas.restore();

            titlePaint.setColor(foreground);
            titlePaint.setTextSize(sp(compact ? 16 : 25));
            titlePaint.setTypeface(Typeface.create("serif", Typeface.NORMAL));
            float padding = dp(compact ? 12 : 16);
            int titleWidth = Math.max(1, (int) (w - padding * 2));
            // Keep long subject words intact on a narrow two-column shelf. At larger font scales the
            // caller uses a wider column, so the normal sp-scaled size still has room to grow.
            float longestWord = 0;
            for (String word : title.split("\\s+")) longestWord = Math.max(longestWord, titlePaint.measureText(word));
            if (!compact && longestWord > titleWidth) titlePaint.setTextSize(titlePaint.getTextSize() * titleWidth / longestWord);
            StaticLayout layout = StaticLayout.Builder.obtain(title, 0, title.length(), titlePaint, titleWidth)
                    .setMaxLines(compact ? 4 : Integer.MAX_VALUE).setEllipsize(android.text.TextUtils.TruncateAt.END)
                    .setIncludePad(false).setLineSpacing(0, 1.04f).setAlignment(Layout.Alignment.ALIGN_NORMAL).build();
            canvas.save();
            canvas.translate(padding, dp(18));
            layout.draw(canvas);
            canvas.restore();

            canvas.save();
            canvas.translate(padding, h - dp(compact ? 43 : 77));
            float scale = dp(compact ? 28 : 38) / 24f;
            canvas.scale(scale, scale);
            paint.setColor(foreground);
            paint.setStrokeWidth(1.15f);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);
            drawGlyph(canvas, paint, iconName(module));
            canvas.restore();
            if (compact) return;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(foreground);
            paint.setAlpha(155);
            paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            paint.setTextSize(sp(11));
            float labelWidth = paint.measureText(context.getString(R.string.app_name));
            if (labelWidth > titleWidth) paint.setTextSize(paint.getTextSize() * titleWidth / labelWidth);
            paint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(context.getString(R.string.app_name), padding, h - dp(18), paint);
            paint.setAlpha(255);
        }
    }

    private static final class Icon extends View {
        private final String name;
        private final int color;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Icon(Context context, String name, int color) { super(context); this.name = name; this.color = color; }

        @Override public void onRtlPropertiesChanged(int direction) {
            super.onRtlPropertiesChanged(direction);
            if ("next".equals(name) || "back".equals(name) || "out".equals(name))
                setScaleX(direction == LAYOUT_DIRECTION_RTL ? -1 : 1);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.save();
            float scale = Math.min(getWidth(), getHeight()) / 24f;
            canvas.translate((getWidth() - 24 * scale) / 2, (getHeight() - 24 * scale) / 2);
            canvas.scale(scale, scale);
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.65f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            drawGlyph(canvas, paint, name);
            canvas.restore();
        }
    }

    private static void line(Canvas c, Paint p, float... xy) {
        Path path = new Path();
        path.moveTo(xy[0], xy[1]);
        for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
        c.drawPath(path, p);
    }

    private static void drawGlyph(Canvas c, Paint p, String name) {
        Path path = new Path();
        switch (name) {
            case "library":
                line(c,p,4,4,4,20); line(c,p,9,3,9,20); line(c,p,14,5,19,20); return;
            case "chat":
                path.moveTo(5,17); path.lineTo(3,21); path.lineTo(10,19);
                path.cubicTo(25,21,26,3,12,3); path.cubicTo(3,3,0,11,5,17);
                c.drawPath(path,p); line(c,p,8,9,16,9); line(c,p,8,13,13,13); return;
            case "clock": c.drawCircle(12,12,9,p); line(c,p,12,7,12,12,16,14); return;
            case "out": line(c,p,5,19,19,5); line(c,p,7,5,19,5,19,17); return;
            case "up": line(c,p,5,15,12,8,19,15); return;
            case "down": line(c,p,5,9,12,16,19,9); return;
            case "cards":
                c.drawRoundRect(7,7,21,20,2,2,p); line(c,p,3,15,3,4,16,4); line(c,p,11,12,17,12); return;
            case "nearby":
                c.drawCircle(12,12,1.6f,p);
                for (int r : new int[]{6,10}) {
                    c.drawArc(12-r,12-r,12+r,12+r,-45,90,false,p);
                    c.drawArc(12-r,12-r,12+r,12+r,135,90,false,p);
                }
                return;
            case "backup": line(c,p,12,15,12,3); line(c,p,7,8,12,3,17,8); line(c,p,3,14,3,21,21,21,21,14); return;
            case "bookmark": line(c,p,5,3,19,3,19,21,12,16,5,21,5,3); return;
            case "edit":
                line(c,p,3,21,4,16,17,3,21,7,8,20,3,21); line(c,p,14,6,18,10); return;
            case "outline":
                for (int y = 6; y <= 18; y += 6) { line(c,p,4,y,5,y); line(c,p,9,y,20,y); }
                return;
            case "text":
                line(c,p,5,8,5,5,19,5,19,8); line(c,p,12,5,12,19); line(c,p,9,19,15,19); return;
            case "grid":
                c.drawRoundRect(3, 3, 10, 10, 1, 1, p); c.drawRoundRect(14, 3, 21, 10, 1, 1, p);
                c.drawRoundRect(3, 14, 10, 21, 1, 1, p); c.drawRoundRect(14, 14, 21, 21, 1, 1, p); return;
            case "download": line(c,p,12,3,12,15); line(c,p,7,10,12,15,17,10); line(c,p,4,17,4,21,20,21,20,17); return;
            case "map": line(c,p,3,5,9,3,15,5,21,3,21,19,15,21,9,19,3,21,3,5); line(c,p,9,3,9,19); line(c,p,15,5,15,21); return;
            case "leaf":
                path.moveTo(20,3); path.cubicTo(8,2,2,7,5,14); path.cubicTo(9,22,21,16,20,3); c.drawPath(path,p);
                line(c,p,3,21,16,8); line(c,p,9,15,9,10); line(c,p,13,11,17,11); return;
            case "code": line(c,p,8,7,3,12,8,17); line(c,p,16,7,21,12,16,17); line(c,p,13,2,11,22); return;
            case "health":
                path.moveTo(12,20); path.cubicTo(6,16,1,11,3,6); path.cubicTo(5,1,10,3,12,6); path.cubicTo(15,1,21,3,21,7); path.cubicTo(22,12,16,17,12,20); c.drawPath(path,p);
                line(c,p,6,10,9,10,11,6,13,14,15,10,18,10); return;
            case "repair":
                path.moveTo(15,3); path.cubicTo(10,2,7,6,9,11); path.lineTo(3,17); path.cubicTo(0,21,5,24,7,21); path.lineTo(13,15); path.cubicTo(18,17,22,13,21,8); path.lineTo(17,11); path.lineTo(13,7); path.close(); c.drawPath(path,p); return;
            case "check": line(c,p,5,12,9,16,19,6); return;
            case "plus": line(c,p,12,5,12,19); line(c,p,5,12,19,12); return;
            case "next": line(c,p,5,12,19,12); line(c,p,14,7,19,12,14,17); return;
            case "back": line(c,p,19,12,5,12); line(c,p,10,7,5,12,10,17); return;
            case "pause": line(c,p,8,5,8,19); line(c,p,16,5,16,19); return;
            case "play": line(c,p,8,5,19,12,8,19,8,5); return;
            case "close": line(c,p,6,6,18,18); line(c,p,6,18,18,6); return;
            case "shield": line(c,p,12,3,20,6,20,12); path.moveTo(20,12); path.cubicTo(20,17,12,21,12,21); path.cubicTo(12,21,4,17,4,12); path.lineTo(4,6); path.lineTo(12,3); c.drawPath(path,p); line(c,p,8,12,11,15,16,9); return;
            case "wifi":
                path.moveTo(2,8); path.quadTo(12,0,22,8); c.drawPath(path,p); path.reset();
                path.moveTo(5,12); path.quadTo(12,6,19,12); c.drawPath(path,p); path.reset();
                path.moveTo(8,16); path.quadTo(12,12,16,16); c.drawPath(path,p); c.drawPoint(12,20,p); return;
            case "settings":
                c.drawCircle(12,12,7,p); c.drawCircle(12,12,2.6f,p);
                for (int i=0;i<8;i++) { double a=i*Math.PI/4; c.drawLine(12+(float)Math.cos(a)*7,12+(float)Math.sin(a)*7,12+(float)Math.cos(a)*10,12+(float)Math.sin(a)*10,p); } return;
            case "storage":
                c.drawRoundRect(3,4,21,20,3,3,p); line(c,p,3,14,21,14); c.drawPoint(17,17,p); return;
            case "pdf":
                line(c,p,5,2,14,2,20,8,20,22,5,22,5,2); line(c,p,14,2,14,8,20,8); line(c,p,8,13,16,13); line(c,p,8,17,14,17); return;
            case "search": c.drawCircle(10.5f,10.5f,6.5f,p); line(c,p,16,16,21,21); return;
            case "sun":
                c.drawCircle(12,12,4,p); for (int i=0;i<8;i++) { double a=i*Math.PI/4; c.drawLine(12+(float)Math.cos(a)*7,12+(float)Math.sin(a)*7,12+(float)Math.cos(a)*10,12+(float)Math.sin(a)*10,p); } return;
            default:
                path.moveTo(12,5); path.cubicTo(9,3,6,3,3,4); path.lineTo(3,19); path.cubicTo(6,18,9,18,12,20); path.cubicTo(15,18,18,18,21,19); path.lineTo(21,4); path.cubicTo(18,3,15,3,12,5); c.drawPath(path,p); line(c,p,12,5,12,20);
        }
    }
}
