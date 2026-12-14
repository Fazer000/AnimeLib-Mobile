package com.example.animelib.ui.views;

import android.content.Context;
import android.graphics.Canvas;
import android.util.AttributeSet;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

public class RightFadingRecyclerView extends RecyclerView {

    public RightFadingRecyclerView(@NonNull Context context) {
        super(context);
    }

    public RightFadingRecyclerView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public RightFadingRecyclerView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    protected float getLeftFadingEdgeStrength() {
        return 0f;
    }

    @Override
    public void draw(@NonNull Canvas c) {
        int saveCount = c.save();
        c.clipRect(getScrollX(), getScrollY(), getScrollX() + getWidth(), getScrollY() + getHeight());
        super.draw(c);
        c.restoreToCount(saveCount);
    }
}
