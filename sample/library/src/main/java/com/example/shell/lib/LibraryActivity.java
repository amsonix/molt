package com.example.shell.lib;

import android.app.Activity;
import android.os.Bundle;

public class LibraryActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.library_overlay);
        int color = getColor(com.example.shell.res.R.color.color_2E79B8);
    }
}
