package com.sony.songpal.mdr.vim.activity;

/** Stands in for Sony's screen of the same name. */
public class MdrCardSecondLayerBaseActivity extends android.app.Activity {
    @Override protected void onCreate(android.os.Bundle b) {
        super.onCreate(b);
        setContentView(new android.widget.FrameLayout(this));
    }
}
