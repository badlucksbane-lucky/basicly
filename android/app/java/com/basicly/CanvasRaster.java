package com.basicly;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Locale;

/**
 * Paints an {@link Xdot.Drawing} on an Android {@link Canvas} at {@link Xdot.Fit}'s size and writes it as a
 * PNG (white background, like Graphviz's PNG). The interpretation of each op follows Graphviz's own xdot
 * semantics: filled shapes are filled with the fill colour and outlined with the pen colour, text is drawn at
 * its baseline with the given alignment and squeezed to the width Graphviz laid out for it. Images are never
 * loaded (counted and skipped by the parser).
 */
final class CanvasRaster implements Graphviz.Raster {
    @Override public Graphviz.Picture draw(Xdot.Drawing d, Xdot.Fit fit, File png) throws IOException {
        Bitmap bm = Bitmap.createBitmap(fit.width, fit.height, Bitmap.Config.ARGB_8888);
        try {
            Canvas c = new Canvas(bm);
            c.drawColor(Color.WHITE);
            new State(c, fit).paint(d);
            File tmp = new File(png.getPath() + ".part");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                if (!bm.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException("PNG encoding failed");
            }
            if (!tmp.renameTo(png)) throw new IOException("cannot rename " + tmp + " to " + png);
            int[] px = new int[fit.width * fit.height];
            bm.getPixels(px, 0, fit.width, 0, 0, fit.width, fit.height);
            long ink = 0;
            for (int p : px) if ((p | 0xff000000) != 0xffffffff) ink++;
            return new Graphviz.Picture(fit.width, fit.height, ink);
        } finally {
            bm.recycle();
        }
    }

    /** The graphics state the ops change: colours, line style, font. */
    private static final class State {
        final Canvas c;
        final Xdot.Fit f;
        int pen = Color.BLACK, fill = Color.BLACK;
        Xdot.Gradient penGrad, fillGrad;
        float lineWidth = 1;          // points
        boolean dashed, dotted;
        double fontSize = 14;
        String fontName = "Times-Roman";
        int fontFlags;

        State(Canvas c, Xdot.Fit f) { this.c = c; this.f = f; }

        void paint(Xdot.Drawing d) {
            for (Xdot.Op o : d.ops) {
                switch (o.kind) {
                    case PEN_COLOR: pen = o.color; penGrad = o.gradient; break;
                    case FILL_COLOR: fill = o.color; fillGrad = o.gradient; break;
                    case STYLE: style(o.text); break;
                    case FONT: fontSize = o.size; fontName = o.text; break;
                    case FONT_FLAGS: fontFlags = o.flags; break;
                    case ELLIPSE: ellipse(o); break;
                    case POLYGON: shape(poly(o.pts, true), o.filled); break;
                    case POLYLINE: shape(poly(o.pts, false), false); break;
                    case BEZIER: shape(bezier(o.pts, o.filled), o.filled); break;
                    case TEXT: text(o); break;
                    case IMAGE: break;      // never loaded
                }
            }
        }

        void style(String s) {
            dashed = dotted = false;
            lineWidth = 1;
            for (String p : Xdot.styleParts(s)) {
                String q = p.toLowerCase(Locale.US);
                if (q.equals("dashed")) dashed = true;
                else if (q.equals("dotted")) dotted = true;
                else if (q.equals("bold")) lineWidth = 2;
                else if (q.equals("solid")) { dashed = dotted = false; }
                else {
                    double w = Xdot.lineWidth(q);
                    if (!Double.isNaN(w)) lineWidth = (float) w;
                }
            }
        }

        Paint stroke() {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.STROKE);
            p.setColor(pen);
            p.setStrokeWidth(Math.max(1f, (float) f.len(lineWidth)));
            p.setStrokeJoin(Paint.Join.ROUND);
            if (dashed) p.setPathEffect(new DashPathEffect(new float[]{(float) f.len(6), (float) f.len(4)}, 0));
            else if (dotted) p.setPathEffect(new DashPathEffect(new float[]{(float) Math.max(1, f.len(1.5)), (float) f.len(3)}, 0));
            if (penGrad != null) p.setShader(shader(penGrad));
            return p;
        }

        Paint filling() {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.FILL);
            p.setColor(fill);
            if (fillGrad != null) p.setShader(shader(fillGrad));
            return p;
        }

        Shader shader(Xdot.Gradient g) {
            if (g.colors.length == 1) return null;
            if (g.radial) {
                float r = (float) Math.max(1, f.len(Math.max(g.r1, g.r0)));
                return new RadialGradient((float) f.px(g.x1), (float) f.py(g.y1), r, g.colors, g.stops, Shader.TileMode.CLAMP);
            }
            return new LinearGradient((float) f.px(g.x0), (float) f.py(g.y0), (float) f.px(g.x1), (float) f.py(g.y1),
                    g.colors, g.stops, Shader.TileMode.CLAMP);
        }

        void ellipse(Xdot.Op o) {
            double cx = o.pts[0], cy = o.pts[1], rx = Math.abs(o.pts[2]), ry = Math.abs(o.pts[3]);
            RectF r = new RectF((float) f.px(cx - rx), (float) f.py(cy + ry), (float) f.px(cx + rx), (float) f.py(cy - ry));
            if (o.filled) c.drawOval(r, filling());
            c.drawOval(r, stroke());
        }

        Path poly(double[] pts, boolean close) {
            Path p = new Path();
            for (int k = 0; k + 1 < pts.length; k += 2) {
                float x = (float) f.px(pts[k]), y = (float) f.py(pts[k + 1]);
                if (k == 0) p.moveTo(x, y); else p.lineTo(x, y);
            }
            if (close) p.close();
            return p;
        }

        Path bezier(double[] pts, boolean close) {
            Path p = new Path();
            if (pts.length < 2) return p;
            p.moveTo((float) f.px(pts[0]), (float) f.py(pts[1]));
            for (int k = 2; k + 5 < pts.length; k += 6) {
                p.cubicTo((float) f.px(pts[k]), (float) f.py(pts[k + 1]), (float) f.px(pts[k + 2]), (float) f.py(pts[k + 3]),
                        (float) f.px(pts[k + 4]), (float) f.py(pts[k + 5]));
            }
            if (close) p.close();
            return p;
        }

        void shape(Path p, boolean filled) {
            if (filled) c.drawPath(p, filling());
            c.drawPath(p, stroke());
        }

        void text(Xdot.Op o) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(pen);
            p.setTextSize(Math.max(1f, (float) f.len(fontSize)));
            p.setTypeface(typeface());
            if ((fontFlags & 4) != 0) p.setUnderlineText(true);
            if ((fontFlags & 32) != 0) p.setStrikeThruText(true);
            p.setTextAlign(o.align < 0 ? Paint.Align.LEFT : o.align > 0 ? Paint.Align.RIGHT : Paint.Align.CENTER);
            float want = (float) f.len(o.width);
            float have = p.measureText(o.text);
            if (want > 0 && have > want * 1.02f) p.setTextScaleX(Math.max(0.5f, want / have));
            c.drawText(o.text, (float) f.px(o.x), (float) f.py(o.y), p);
        }

        Typeface typeface() {
            String n = fontName == null ? "" : fontName.toLowerCase(Locale.US);
            Typeface base = n.contains("courier") || n.contains("mono") ? Typeface.MONOSPACE
                    : n.contains("helvetica") || n.contains("arial") || n.contains("sans") ? Typeface.SANS_SERIF : Typeface.SERIF;
            boolean bold = (fontFlags & 1) != 0 || n.contains("bold");
            boolean italic = (fontFlags & 2) != 0 || n.contains("italic") || n.contains("oblique");
            int st = bold && italic ? Typeface.BOLD_ITALIC : bold ? Typeface.BOLD : italic ? Typeface.ITALIC : Typeface.NORMAL;
            return Typeface.create(base, st);
        }
    }
}
