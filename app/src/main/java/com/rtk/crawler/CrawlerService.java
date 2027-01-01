package com.rtk.crawler;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

public class CrawlerService extends Service {
    static final String ACTION_START = "com.rtk.crawler.START";
    static final String ACTION_STOP = "com.rtk.crawler.STOP";
    private static final String CHANNEL_ID = "crawler";

    private volatile StopFlag stopFlag = new StopFlag();
    private volatile boolean running = false;
    private Thread worker;

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "搬运任务", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("抓取与发布进度");
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("困困搬运助手运行中")
                .setContentText("正在乖乖搬运，点我查看日志")
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopFlag.stop = true;
            if (worker != null) worker.interrupt();
            Logger.log("收到停止请求");
            return START_NOT_STICKY;
        }
        if (running) {
            Logger.log("任务已在运行");
            return START_NOT_STICKY;
        }
        final String account = intent == null ? "" : intent.getStringExtra("account");
        final String password = intent == null ? "" : intent.getStringExtra("password");
        final String proxy = intent == null ? "" : intent.getStringExtra("proxy");
        final int pages = intent == null ? 1 : intent.getIntExtra("pages", 1);
        final int maxPublish = intent == null ? Cfg.MAX_PUBLISH_PER_DAY : intent.getIntExtra("maxPublish", Cfg.MAX_PUBLISH_PER_DAY);
        final String skipKeywords = intent == null ? "" : (intent.getStringExtra("skipKeywords") == null ? "" : intent.getStringExtra("skipKeywords"));
        final boolean publish = intent != null && intent.getBooleanExtra("publish", false);
        final boolean dryRun = intent == null || intent.getBooleanExtra("dryRun", true);

        startForeground(1, buildNotification());
        running = true;
        stopFlag = new StopFlag();
        final StopFlag flag = stopFlag;
        final String acc = account == null ? "" : account;
        final String pwd = password == null ? "" : password;
        final String px = proxy == null ? "" : proxy;
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                Db db = new Db(CrawlerService.this);
                Api api = new Api(db, flag);
                try {
                    if (!px.isEmpty()) api.setProxy(px);
                    Logger.log("登录 " + mask(acc));
                    api.login(acc, pwd);
                    Logger.log("登录成功 uid=" + api.uid);
                    new Pipeline(CrawlerService.this, db, api, flag).run(pages, publish, dryRun, maxPublish, skipKeywords);
                } catch (Throwable t) {
                    Logger.log("错误: " + Pipeline.describe(t));
                } finally {
                    running = false;
                    try { stopForeground(true); } catch (Exception ignored) {}
                    stopSelf();
                }
            }
        }, "rtk-worker");
        worker.start();
        return START_NOT_STICKY;
    }

    private static String mask(String account) {
        if (account.length() <= 5) return account;
        return account.substring(0, 3) + "****" + account.substring(account.length() - 2);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
