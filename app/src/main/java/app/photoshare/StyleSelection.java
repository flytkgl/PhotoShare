package app.photoshare;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

/** The editor and the batch picker share the same parameter order. */
final class StyleSelection {
    static final int LIGHT=1, COLOR=2, PORTRAIT=3;
    private static final int[] LIGHT_KEYS={Recipe.EXPOSURE,Recipe.CONTRAST,Recipe.HIGHLIGHTS,
            Recipe.SHADOWS,Recipe.MIDTONES,Recipe.WHITES,Recipe.BLACKS};
    private static final int[] COLOR_KEYS={Recipe.TEMPERATURE,Recipe.TINT,Recipe.VIBRANCE,Recipe.SATURATION,Recipe.HUE};
    private static final int[] PORTRAIT_KEYS=IntStream.range(0,Recipe.FACE_COUNT)
            .filter(k->k!=Recipe.NOSE_HL).toArray();
    static int[] parameters(int group){
        if(group==PORTRAIT)return PORTRAIT_KEYS;
        return group==LIGHT?LIGHT_KEYS:COLOR_KEYS;
    }

    final boolean[] tune=new boolean[Recipe.ADJUST.length];
    final boolean[] portrait=new boolean[Recipe.FACE_COUNT];
    boolean filter,curves,hsl,grading,watermark;

    StyleSelection(Recipe source){
        for(int i=0;i<tune.length;i++)tune[i]=i!=Recipe.EXPOSURE && source.tune[i]!=0;
        for(int i=0;i<portrait.length;i++)portrait[i]=source.face[i]!=0;
        filter=source.filterEdited();
        curves=source.curves.edited();
        hsl=source.hslEdited();
        grading=source.gradeEdited();
    }
    int count(int group){
        int n=0;
        boolean[] selected=group==PORTRAIT?portrait:tune;
        for(int k:parameters(group))if(selected[k])n++;
        return n;
    }
    boolean empty(){
        return !filter&&!curves&&!hsl&&!grading&&!watermark&&count(LIGHT)+count(COLOR)+count(PORTRAIT)==0;
    }
    String summary(){
        List<String> names=new ArrayList<>();
        if(filter)names.add("滤镜");
        if(count(LIGHT)>0)names.add("光影");
        if(count(COLOR)>0)names.add("色彩");
        if(hsl)names.add("分色");
        if(grading)names.add("分级");
        if(curves)names.add("曲线");
        if(count(PORTRAIT)>0)names.add("人像");
        if(watermark)names.add("水印");
        if(names.isEmpty())return "请选择参数";
        return String.join("、",names)+(tune[Recipe.EXPOSURE]?"":" · 保留各张曝光");
    }
    void copy(Recipe source,Recipe target){
        if(filter)target.filterFrom(source);
        for(int i=0;i<tune.length;i++)if(tune[i])target.tune[i]=source.tune[i];
        if(hsl)target.hsl=source.hsl.clone();
        if(grading){
            target.grade=source.grade.clone();
            target.blend=source.blend;
            target.balance=source.balance;
        }
        if(curves)target.curves=new Curves(source.curves);
        for(int i=0;i<portrait.length;i++)if(portrait[i])target.face[i]=source.face[i];
        if(watermark)target.watermarkFrom(source);
    }
    // Restore a batch field only while it still holds the value the batch wrote; later manual
    // adjustments (and even a single-photo undo) win.
    void revertUnchanged(Recipe before,Recipe applied,Recipe current){
        if(filter && current.sameFilter(applied))current.filterFrom(before);
        for(int i=0;i<tune.length;i++)
            if(tune[i] && current.tune[i]==applied.tune[i])current.tune[i]=before.tune[i];
        if(hsl && java.util.Arrays.equals(current.hsl,applied.hsl))current.hsl=before.hsl.clone();
        if(grading && java.util.Arrays.equals(current.grade,applied.grade) &&
                current.blend==applied.blend && current.balance==applied.balance){
            current.grade=before.grade.clone();
            current.blend=before.blend;
            current.balance=before.balance;
        }
        if(curves && current.curves.same(applied.curves))current.curves=new Curves(before.curves);
        for(int i=0;i<portrait.length;i++)
            if(portrait[i] && current.face[i]==applied.face[i])current.face[i]=before.face[i];
        if(watermark && current.sameWatermark(applied))current.watermarkFrom(before);
    }
}
