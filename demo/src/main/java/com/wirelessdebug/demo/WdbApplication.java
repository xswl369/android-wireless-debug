package com.wirelessdebug.demo;

import android.app.Application;

import com.wirelessdebug.WdbContext;
import com.wirelessdebug.service.ShizukuBootstrap;

/**
 * Demo 入口：初始化库上下文，并自动释放 Shizuku 资产 / 尝试拉起 Shizuku server。
 */
public class WdbApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        WdbContext.init(this);
        ShizukuBootstrap.onAppStart(this);
    }
}
