package cz.courierledger.ocr;

import java.util.ArrayList;
import java.util.List;

/** Isolate compact coloured symbols next to the amounts on a dark order list.
 * Coordinates refer to the downsampled, upright image. A whole column cannot
 * be cut off: customer names, postal codes and time windows may extend into it.
 */
final class OrderBadges {
    static final class Box {
        final int left, top, right, bottom;
        boolean cool;
        Box(int l, int t, int r, int b) { left=l; top=t; right=r; bottom=b; }
        int width() { return right-left; }
        int height() { return bottom-top; }
        int x() { return (left+right)/2; }
        int y() { return (top+bottom)/2; }
    }

    private static boolean ink(int p) {
        int r=(p>>16)&255, g=(p>>8)&255, b=p&255;
        return (g>=102 && g-r>=43 && g>=b-16) ||
               (b>=147 && b-r>=111 && g-r>=64) ||
               (r>=130 && r-g>=48 && b-g>=10) ||
               (r>=153 && r-g>=20 && g-b>=59);
    }

    // Reuse the caller's scratch pixels as visited flags. Cap the queue and
    // ignore large, continuous patches (e.g. the table around a phone).
    static List<Box> detect(int[] pixels, int w, int h) {
        int start=w/3, min=Math.max(6, w/90), max=Math.min(w/7, h/6);
        List<Box> icons=new ArrayList<>();
        if (min>max) return icons;
        int[] queue=new int[max*max+1];
        // Preserve the difference between cool badges and red warning names.
        for (int i=0;i<pixels.length;i++) {
            int p=pixels[i];
            pixels[i]=!ink(p) ? 0 : (((p>>8)&255)>((p>>16)&255) ? 2 : 1);
        }
        for (int y=0;y<h;y++) for (int x=start;x<w;x++) {
            int p=y*w+x;
            if (pixels[p]==0) continue;
            int cool=pixels[p]-1;
            int l=x, r=x, b=y;
            int end=1;
            queue[0]=p;
            pixels[p]=0;
            boolean overflow=false;
            for (int i=0;i<end;i++) {
                int row=queue[i]/w, col=queue[i]%w;
                l=Math.min(l,col); r=Math.max(r,col); b=Math.max(b,row);
                for (int yy=Math.max(row-2,0); yy<=Math.min(row+2,h-1); yy++)
                    for (int xx=Math.max(col-2,start); xx<=Math.min(col+2,w-1); xx++) {
                        int n=yy*w+xx;
                        if (pixels[n]==0) continue;
                        cool+=pixels[n]-1;
                        pixels[n]=0;
                        if (end<queue.length) queue[end++]=n;
                        else overflow=true;
                    }
            }
            int dx=r-l+1, dy=b-y+1;
            if (!overflow && dx>=min && dy>=min*.58 && dx<=max && dy<=max &&
                    dy<=dx*1.5 && dx<=dy*2.22 && end>=dx*dy*.09 && icons.size()<192) {
                Box icon=new Box(l,y,r+1,b+1);
                icon.cool=cool>end/3;
                icons.add(icon);
            }
        }

        List<Box> result=new ArrayList<>();
        for (Box first:icons) {
            double unit=first.width();
            if (first.x()<w*.4) continue;
            // Need a row of at least three equally spaced icon-sized shapes.
            List<Box> row=new ArrayList<>();
            for (Box other:icons) {
                double offset=(other.x()-first.x())/unit;
                if (offset>=0 && offset<5.7 && Math.abs(first.y()-other.y())<=unit*.40 &&
                    other.width()>=unit*.60 && other.width()<=unit*1.4) row.add(other);
            }
            if (row.size()<3) continue;
            row.sort((a,b)->Integer.compare(a.left,b.left));
            boolean regular=true, hasCool=false;
            for (Box icon:row) hasCool|=icon.cool;
            for (int i=1;i<row.size();i++) {
                int step=row.get(i).x()-row.get(i-1).x();
                if (step<unit*.92 || step>unit*2.08) regular=false;
            }
            if (!regular || !hasCool) continue;
            for (Box other:icons) {
                // In the second line there may be just a single receipt.
                if (row.contains(other) || (other.y()-first.y()>=unit*.75 &&
                    other.y()-first.y()<=unit*1.87 && other.width()>=unit*.60 &&
                    other.width()<=unit*1.42 && other.x()>=first.x()-unit*.30 &&
                    other.x()<=first.x()+unit*4.85)) {
                    if (!result.contains(other)) result.add(other);
                }
            }
        }
        return result;
    }
}
