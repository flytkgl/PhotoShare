package app.photoshare;

import android.content.Context;
import android.graphics.*;
import android.view.View;

final class Glyph extends View {
    private final int kind;
    private int color;
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    Glyph(Context c,int icon,int tint) {
        super(c);
        kind=icon;
        color=tint;
    }
    void tint(int value){if(color!=value){color=value;invalidate();}}
    @Override protected void onDraw(Canvas c) {
        float s=Math.min(getWidth()-getPaddingLeft()-getPaddingRight(),getHeight()-getPaddingTop()-getPaddingBottom())/24f;
        c.translate((getWidth()-24*s)/2,(getHeight()-24*s)/2);
        c.scale(s,s);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.65f);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeCap(Paint.Cap.ROUND);
        switch(kind) {
            case 22:
                p.setStrokeWidth(3);
                c.drawLine(4,12,10,18,p);
                c.drawLine(10,18,20,6,p);
                break;
            case 18:
                c.drawLines(new float[]{15.5f,3.5f,7,12,7,12,15.5f,20.5f},p);
                break;
            case 19:
                c.drawLines(new float[]{9,5,16,12,16,12,9,19},p);
                break;
            case 20:
                c.drawLines(new float[]{7,5,7,2,7,2,22,2,22,2,22,17,22,17,19,17},p);
                c.drawRoundRect(2,6,18,21,2,2,p);
                c.drawCircle(7,11,1.6f,p);
                c.drawLines(new float[]{2,18,8,14,8,14,11,16,11,16,18,11},p);
                break;
            case 21:
                c.drawRoundRect(3,5,21,19,2,2,p);
                c.drawLine(12,2,12,22,p);
                p.setStyle(Paint.Style.FILL);
                c.drawRect(4,5,12,19,p);
                break;
            case 17:
                Path stack=new Path();
                stack.moveTo(12,2);
                stack.lineTo(22,7);
                stack.lineTo(12,12);
                stack.lineTo(2,7);
                stack.close();
                c.drawPath(stack,p);
                c.drawLines(new float[]{2,12,12,17,12,17,22,12,2,17,12,22,12,22,22,17},p);
                break;
            case 0:
                c.drawCircle(12,8,5.6f,p);
                c.drawCircle(8,15,5.6f,p);
                c.drawCircle(16,15,5.6f,p);
                break;
            case 1:
                for(int i=0;i<3;i++){
                    int y=5+7*i,x=i==1?8:16;
                    c.drawLine(3,y,x-2.5f,y,p);
                    c.drawLine(x+2.5f,y,21,y,p);
                    c.drawCircle(x,y,2.4f,p);
                }
                break;
            case 2:
                c.drawLines(new float[]{6,2,6,18,6,18,22,18,2,6,18,6,18,6,18,22},p);
                break;
            case 3:
                c.drawRoundRect(2,5,22,19,3,3,p);
                c.drawLines(new float[]{7,10,9,15,9,15,12,10,12,10,15,15,15,15,17,10},p);
                break;
            case 13:
            case 14:
                if(kind==14){c.translate(24,0);c.scale(-1,1);}
                c.drawLines(new float[]{9,4,3,10,3,10,9,16},p);
                Path bend=new Path();
                bend.moveTo(3,10);
                bend.lineTo(13,10);
                bend.cubicTo(19,10,21,13,21,19);
                c.drawPath(bend,p);
                break;
            case 15:
                c.drawRoundRect(2,5,22,19,3,3,p);
                c.drawLine(8,6,8,18,p);
                c.drawLine(16,6,16,18,p);
                break;
            case 16:
                c.drawLines(new float[]{6,15,12,9,12,9,18,15},p);
                break;
            case 5:
                c.drawArc(4,5,20,21,180,285,false,p);
                c.drawLines(new float[]{4,3,4,10,4,10,11,10},p);
                break;
            case 6:
                c.drawLine(4,12,20,12,p);
                c.drawLine(12,4,12,20,p);
                break;
            case 7:
                c.drawLines(new float[]{4,8,4,20,4,20,16,20,9,3,21,3,21,3,21,15,7,17,19,5},p);
                break;
            case 8:
                c.drawLines(new float[]{5,5,19,19,5,19,19,5},p);
                break;
            case 12:
                c.drawLines(new float[]{3,3,3,21,3,21,21,21},p);
                Path curve=new Path();
                curve.moveTo(6,17);
                curve.cubicTo(16,17,10,5,20,5);
                c.drawPath(curve,p);
                c.drawCircle(13,11,2,p);
                break;
            case 11:
                Path drop=new Path();
                drop.moveTo(12,2);
                drop.cubicTo(10,6,4.5f,10,4.5f,14);
                drop.cubicTo(4.5f,24,19.5f,24,19.5f,14);
                drop.cubicTo(19.5f,10,14,6,12,2);
                drop.close();
                c.drawPath(drop,p);
                c.drawArc(8,10,16,18,0,90,false,p);
                break;
            case 23:
                c.drawCircle(7,8,4.2f,p);
                c.drawCircle(17,8,4.2f,p);
                c.drawCircle(12,16.5f,4.2f,p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(7,8,1.3f,p);
                c.drawCircle(17,8,1.3f,p);
                c.drawCircle(12,16.5f,1.3f,p);
                break;
            case 10:
                c.drawRoundRect(2,4,22,20,3,3,p);
                c.drawCircle(15.8f,9,1.6f,p);
                c.drawLines(new float[]{3,17,9,11,9,11,16,19,14,17,18,13,18,13,22,17},p);
                break;
        }
    }
}
