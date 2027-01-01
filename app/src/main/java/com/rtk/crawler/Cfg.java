package com.rtk.crawler;

/** Fixed protocol constants taken from the 2027-01-01 captures and 8.0.66 APK. */
final class Cfg {
    static final String BASE = "http://rtkapi.ruansky.net";
    static final String API2_BASE = "https://rtkapi2.ruansky.net";
    static final String PUBLISH_BASE = API2_BASE;
    static final String UPLOAD = "http://down2-1.ruansky.com:8080/html/filelist/uploadBbsImg";
    static final String APK_UPLOAD = "http://down2-1.ruansky.com:8080/html/file/appsUploadApk";
    static final String CHANNEL = "rtk";
    static final String VERSION = "8730";
    static final String API_LEVEL = "34";
    static final String PHONE_MODEL = "realme_RMX3372";
    static final String OS_INFO = "V1__ColorOS__V14.0.0";
    static final String OS_VERSION = "14";
    static final String DEVICE_ID = "fb4b158045a87691";
    static final String DEVICE_NAME = "realme_RMX3372";
    static final String DI = "2a0851b4bf19678a54d9";
    static final String UA = "okhttp/3.6.0";
    static final String AES_KEY = "P.8CGq@Wr~Vs]!4!";
    static final String AES_IV_B64 = "UC44Q0dxQFdyflZzXSE0IQ==";

    static final long MIN_DELAY = 1200;
    static final long MAX_DELAY = 3000;
    static final long DOWN_MIN_DELAY = 300;
    static final long DOWN_MAX_DELAY = 800;
    static final long UP_MIN_DELAY = 800;
    static final long UP_MAX_DELAY = 2000;
    static final long PUB_MIN_DELAY = 20000;
    static final long PUB_MAX_DELAY = 45000;
    static final int MAX_RETRIES = 3;
    static final int COOLDOWN_SECONDS = 1800;
    static final int MAX_PUBLISH_PER_DAY = 10;
    static final int MAX_DOWNLOAD_PER_DAY = 300;
    static final int FOLLOWS_PAGE_LIMIT = 10;
    static final int MAX_USERS = 50;
    static final int WORKS_PAGES_PER_USER = 2;
    static final int MAX_SELF_PAGES = 30;
    static final int MAX_IMAGES_PER_WORK = 9;
    static final int PHASH_THRESHOLD = 6;
    static final int JPEG_QUALITY = 90;
    static final int MAX_SIDE = 1280;
    static final long MAX_DOWNLOAD_BYTES = 2L * 1024 * 1024 * 1024;
    static final long MAX_APK_BYTES = 200L * 1024 * 1024;
    static final int UPLOAD_CHUNK = 2 * 1024 * 1024;
    static final String TAGS = "1";
}
