package com.example.shell.lib;

import android.content.Context;
import android.content.res.TypedArray;
import android.util.AttributeSet;
import android.view.View;

public class LibraryView extends View {

    public int fullscreenBackgroundColor;
    public int fullscreenTextColor;

    public LibraryView(Context context) {
        super(context);
    }

    public LibraryView(Context context, AttributeSet attrs) {
        super(context, attrs);
        readStyleable(context, attrs);
    }

    public LibraryView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        readStyleable(context, attrs);
    }

    public LibraryView(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
        super(context, attrs, defStyleAttr, defStyleRes);
        readStyleable(context, attrs);
    }

    private void readStyleable(Context context, AttributeSet attrs) {
        TypedArray a = context.obtainStyledAttributes(attrs, R.styleable.LibraryView);
        try {
            fullscreenBackgroundColor = a.getColor(
                    R.styleable.LibraryView_fullscreenBackgroundColor, 0);
            fullscreenTextColor = a.getColor(
                    R.styleable.LibraryView_fullscreenTextColor, 0);
        } finally {
            a.recycle();
        }
    }
}
