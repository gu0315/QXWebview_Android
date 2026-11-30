package com.energy.chery_android;

import android.content.Intent;
import android.os.Bundle;
import androidx.appcompat.app.AppCompatActivity;

public class MainActivity extends AppCompatActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 任务栈里已有页面(如 H5)时,点桌面图标不重复创建首页,直接回到原页面。
        // 场景:App 首次由安装器「打开」/ adb / 推送等非桌面入口启动,之后再点桌面图标,
        // 系统会在原任务栈上再建一个首页,把 H5 盖住,看起来像「回到前台重新加载到了首页」。
        Intent launch = getIntent();
        if (!isTaskRoot() && launch != null
                && Intent.ACTION_MAIN.equals(launch.getAction())
                && launch.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            finish();
            return;
        }
//        BridgeHostManager.init();
        setContentView(R.layout.activity_main);
    }
}
