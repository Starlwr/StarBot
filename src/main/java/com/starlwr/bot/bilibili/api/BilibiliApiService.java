package com.starlwr.bot.bilibili.api;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONWriter;
import com.starlwr.bot.bilibili.account.Cookies;
import com.starlwr.bot.bilibili.api.exception.NetworkException;
import com.starlwr.bot.bilibili.api.exception.RequestFailedException;
import com.starlwr.bot.bilibili.api.exception.ResponseCodeException;
import com.starlwr.bot.bilibili.api.exception.RetryRequestedException;
import com.starlwr.bot.bilibili.api.model.BilibiliEmojiInfo;
import com.starlwr.bot.bilibili.api.model.BilibiliUserInfo;
import com.starlwr.bot.bilibili.api.model.Danmu;
import com.starlwr.bot.bilibili.api.model.DanmuType;
import com.starlwr.bot.bilibili.api.model.FansMedal;
import com.starlwr.bot.bilibili.api.model.Gift;
import com.starlwr.bot.bilibili.api.model.Guard;
import com.starlwr.bot.bilibili.api.model.Room;
import com.starlwr.bot.bilibili.api.model.Up;
import com.starlwr.bot.bilibili.api.sign.BilibiliTicketUtil;
import com.starlwr.bot.bilibili.api.sign.BilibiliWbiUtil;
import com.starlwr.bot.bilibili.api.sign.WebSign;
import com.starlwr.bot.bilibili.config.StarBotBilibiliProperties;
import com.starlwr.bot.bilibili.dynamic.Dynamic;
import com.starlwr.bot.bilibili.live.connection.ConnectAddress;
import com.starlwr.bot.bilibili.live.connection.ConnectInfo;
import com.starlwr.bot.core.cache.StarBotCache;
import com.starlwr.bot.core.cache.StarBotCacheDefinition;
import com.starlwr.bot.core.cache.StarBotCacheSerializer;
import com.starlwr.bot.core.cache.StarBotCacheService;
import com.starlwr.bot.core.event.model.UserInfo;
import com.starlwr.bot.core.http.HttpService;
import com.starlwr.bot.core.plugin.StarBotComponent;
import com.starlwr.bot.core.util.MathUtil;
import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.ListUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.classify.BinaryExceptionClassifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.retry.backoff.FixedBackOffPolicy;
import org.springframework.retry.policy.SimpleRetryPolicy;
import org.springframework.retry.support.RetryTemplate;

import java.awt.image.BufferedImage;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Bilibili API 请求服务
 */
@Slf4j
@StarBotComponent
public class BilibiliApiService {
    private static final StarBotCacheSerializer<Up> UP_SERIALIZER = StarBotCacheSerializer.json(Up.class);

    private static final StarBotCacheSerializer<Gift> GIFT_SERIALIZER = StarBotCacheSerializer.json(Gift.class);

    private final StarBotBilibiliProperties properties;

    private final HttpService http;

    private final StarBotCache<String, Up> upInfoByUidCache;

    private final StarBotCache<String, Up> upInfoByRoomIdCache;

    private final StarBotCache<String, Gift> giftCache;

    private final StarBotCache<String, String> guardCache;

    private final RetryTemplate retryTemplate = new RetryTemplate();

    private final BinaryExceptionClassifier retryableExceptionClassifier = new BinaryExceptionClassifier(List.of(NetworkException.class, SocketException.class, SocketTimeoutException.class, RetryRequestedException.class));

    private WebSign sign;

    @Getter
    @Setter
    private Cookies cookies = new Cookies();

    private final DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Autowired
    public BilibiliApiService(StarBotBilibiliProperties properties, HttpService http, StarBotCacheService cacheService) {
        this.properties = properties;
        this.http = http;
        upInfoByUidCache = cacheService.getCache(new StarBotCacheDefinition<>("bilibili.api.getUpInfoByUid", String.class, Up.class, Duration.ofMinutes(5), 10000L, StarBotCacheSerializer.STRING, UP_SERIALIZER));
        upInfoByRoomIdCache = cacheService.getCache(new StarBotCacheDefinition<>("bilibili.api.getUpInfoByRoomId", String.class, Up.class, Duration.ofMinutes(5), 10000L, StarBotCacheSerializer.STRING, UP_SERIALIZER));
        Duration giftTtl = Duration.ofMinutes(properties.getCache().getGiftCacheExpireMinutes());
        giftCache = cacheService.getCache(new StarBotCacheDefinition<>("bilibili.gift", String.class, Gift.class, giftTtl, null, StarBotCacheSerializer.STRING, GIFT_SERIALIZER));
        guardCache = cacheService.getCache(new StarBotCacheDefinition<>("bilibili.guard", String.class, String.class, null, null, StarBotCacheSerializer.STRING, StarBotCacheSerializer.STRING));
    }

    @PostConstruct
    private void init() {
        retryableExceptionClassifier.setTraverseCauses(true);

        SimpleRetryPolicy retryPolicy = new SimpleRetryPolicy(properties.getNetwork().getApiRetryMaxTimes(), retryableExceptionClassifier);
        retryTemplate.setRetryPolicy(retryPolicy);

        FixedBackOffPolicy backOffPolicy = new FixedBackOffPolicy();
        backOffPolicy.setBackOffPeriod(properties.getNetwork().getApiRetryInterval());
        retryTemplate.setBackOffPolicy(backOffPolicy);
    }

    /**
     * 获取请求 bilibili API 时所需的 HTTP 请求头
     *
     * @return HTTP 请求头
     */
    public Map<String, String> getBilibiliHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Referer", "https://www.bilibili.com");
        headers.put("User-Agent", properties.getNetwork().getUserAgent());
        if (StringUtils.isNotBlank(cookies.getSessData()) && StringUtils.isNotBlank(cookies.getBiliJct()) && StringUtils.isNotBlank(cookies.getBuvid3())) {
            StringJoiner cookie = new StringJoiner("; ");
            cookie.add("SESSDATA=" + cookies.getSessData());
            cookie.add("buvid3=" + cookies.getBuvid3());
            cookie.add("bili_jct=" + cookies.getBiliJct());
            if (StringUtils.isNotBlank(cookies.getDedeUserId())) {
                cookie.add("DedeUserID=" + cookies.getDedeUserId());
            }
            if (StringUtils.isNotBlank(cookies.getDedeUserIdCkMd5())) {
                cookie.add("DedeUserID__ckMd5=" + cookies.getDedeUserIdCkMd5());
            }
            if (StringUtils.isNotBlank(cookies.getSid())) {
                cookie.add("sid=" + cookies.getSid());
            }
            cookie.add("bili_ticket=" + sign.getTicket());
            cookie.add("bili_ticket_expires=" + sign.getTicketExpires());
            headers.put("Cookie", cookie.toString());
        }
        return headers;
    }

    /**
     * 使用默认 bilibili 请求头 GET 请求 bilibili API
     * @param url URL
     * @return 请求结果
     */
    public JSONObject requestBilibiliApi(String url) {
        return requestBilibiliApi(url, "GET", getBilibiliHeaders(), new HashMap<>(), JSONObject.class);
    }

    /**
     * 使用默认 bilibili 请求头 POST 请求 bilibili API
     * @param url URL
     * @param params 请求参数
     * @return 请求结果
     */
    public JSONObject requestBilibiliApi(String url, Map<String, Object> params) {
        return requestBilibiliApi(url, "POST", getBilibiliHeaders(), params, JSONObject.class);
    }

    /**
     * 使用默认 bilibili 请求头 GET 请求返回列表的 bilibili API
     * @param url URL
     * @return 请求结果
     */
    public JSONArray requestBilibiliApiForArray(String url) {
        return requestBilibiliApi(url, "GET", getBilibiliHeaders(), new HashMap<>(), JSONArray.class);
    }

    /**
     * 使用默认 bilibili 请求头 POST 请求返回列表的 bilibili API
     * @param url URL
     * @param params 请求参数
     * @return 请求结果
     */
    public JSONArray requestBilibiliApiForArray(String url, Map<String, Object> params) {
        return requestBilibiliApi(url, "POST", getBilibiliHeaders(), params, JSONArray.class);
    }

    /**
     * 请求 bilibili API
     * @param url URL
     * @param method 请求方法，GET 或 POST
     * @param headers 请求头
     * @param params 请求参数
     * @param type 返回类型，JSONObject 或 JSONArray
     * @return 请求结果
     * @param <T> 返回值类型
     */
    public <T> T requestBilibiliApi(String url, String method, Map<String, String> headers, Map<String, Object> params, Class<T> type) {
        return executeWithRetry(() -> doRequestBilibiliApi(url, method, headers, params, type));
    }

    /**
     * 使用默认 bilibili 请求头异步 GET 请求 bilibili API
     * @param url URL
     * @return 异步请求结果
     */
    public CompletableFuture<JSONObject> asyncRequestBilibiliApi(String url) {
        return asyncRequestBilibiliApi(url, "GET", getBilibiliHeaders(), new HashMap<>(), JSONObject.class);
    }

    /**
     * 异步请求 bilibili API
     * @param url URL
     * @param method 请求方法，GET 或 POST
     * @param headers 请求头
     * @param params 请求参数
     * @param type 返回类型，JSONObject 或 JSONArray
     * @return 异步请求结果
     * @param <T> 返回值类型
     */
    public <T> CompletableFuture<T> asyncRequestBilibiliApi(String url, String method, Map<String, String> headers, Map<String, Object> params, Class<T> type) {
        return executeAsyncWithRetry(() -> doAsyncRequestBilibiliApi(url, method, headers, params, type), 1);
    }

    /**
     * 执行带重试的同步请求
     * @param request 请求方法
     * @return 请求结果
     * @param <T> 返回值类型
     */
    private <T> T executeWithRetry(Supplier<T> request) {
        return retryTemplate.execute(retryContext -> request.get());
    }

    /**
     * 执行带重试的异步请求
     * @param request 异步请求方法
     * @param attempts 当前请求次数
     * @return 异步请求结果
     * @param <T> 返回值类型
     */
    private <T> CompletableFuture<T> executeAsyncWithRetry(Supplier<CompletableFuture<T>> request, int attempts) {
        return request.get().exceptionallyCompose(exception -> {
            Throwable cause = exception instanceof CompletionException && exception.getCause() != null
                    ? exception.getCause()
                    : exception;
            if (attempts >= properties.getNetwork().getApiRetryMaxTimes() || !retryableExceptionClassifier.classify(cause)) {
                return CompletableFuture.failedFuture(cause);
            }

            return waitForRetryInterval().thenCompose(ignored -> executeAsyncWithRetry(request, attempts + 1));
        });
    }

    /**
     * 等待接口请求重试间隔
     * @return 重试间隔结束后完成的 Future
     */
    private CompletableFuture<Void> waitForRetryInterval() {
        CompletableFuture<Void> future = new CompletableFuture<>();
        CompletableFuture.delayedExecutor(properties.getNetwork().getApiRetryInterval(), TimeUnit.MILLISECONDS, Runnable::run)
                .execute(() -> future.complete(null));
        return future;
    }

    /**
     * 执行单次同步 bilibili API 请求
     * @param url URL
     * @param method 请求方法，GET 或 POST
     * @param headers 请求头
     * @param params 请求参数
     * @param type 返回类型，JSONObject 或 JSONArray
     * @return 请求结果
     * @param <T> 返回值类型
     */
    private <T> T doRequestBilibiliApi(String url, String method, Map<String, String> headers, Map<String, Object> params, Class<T> type) {
        JSONObject result;

        if ("GET".equalsIgnoreCase(method)) {
            result = http.getJson(url, headers);
        } else if ("POST".equalsIgnoreCase(method)) {
            result = http.postJsonAsForm(url, headers, params);
        } else {
            throw new IllegalArgumentException("不支持的请求方法: " + method);
        }

        return parseBilibiliApiResponse(result, type);
    }

    /**
     * 执行单次异步 bilibili API 请求
     * @param url URL
     * @param method 请求方法，GET 或 POST
     * @param headers 请求头
     * @param params 请求参数
     * @param type 返回类型，JSONObject 或 JSONArray
     * @return 异步请求结果
     * @param <T> 返回值类型
     */
    private <T> CompletableFuture<T> doAsyncRequestBilibiliApi(String url, String method, Map<String, String> headers, Map<String, Object> params, Class<T> type) {
        CompletableFuture<JSONObject> result;

        if ("GET".equalsIgnoreCase(method)) {
            result = http.asyncGetJson(url, headers);
        } else if ("POST".equalsIgnoreCase(method)) {
            result = http.asyncPostJsonAsForm(url, headers, params);
        } else {
            return CompletableFuture.failedFuture(new IllegalArgumentException("不支持的请求方法: " + method));
        }

        return result.thenApply(response -> parseBilibiliApiResponse(response, type));
    }

    /**
     * 解析 bilibili API 返回数据
     * @param result API 原始返回数据
     * @param type 返回类型，JSONObject 或 JSONArray
     * @return 解析后的请求结果
     * @param <T> 返回值类型
     */
    private <T> T parseBilibiliApiResponse(JSONObject result, Class<T> type) {
        if (!result.containsKey("code")) {
            throw new RequestFailedException("API 返回数据未含 code 字段: " + result);
        }

        Integer code = result.getInteger("code");
        if (code != 0) {
            // 4101130: 请求数据发生错误，请刷新或稍后重试, 4101131: 加载错误，请稍后再试, 4101132: 加载错误，请稍后再试, 22015: 您的账号异常，请稍后再试, 1024: timeout
            if (code == 4101130 || code == 4101131 || code == 4101132 || code == 22015 || code == 1024) {
                throw new NetworkException(code);
            }
            String message = result.containsKey("message") ? result.getString("message") : "接口未返回错误信息";
            throw new ResponseCodeException(code, message);
        }

        if (result.containsKey("data")) {
            if (type == JSONArray.class) {
                return type.cast(result.getJSONArray("data"));
            } else if (type == JSONObject.class) {
                return type.cast(result.getJSONObject("data"));
            } else {
                throw new IllegalArgumentException("返回类型参数只能为 JSONObject 或 JSONArray");
            }
        } else if (result.containsKey("result")) {
            if (type == JSONArray.class) {
                return type.cast(result.getJSONArray("result"));
            } else if (type == JSONObject.class) {
                return type.cast(result.getJSONObject("result"));
            } else {
                throw new IllegalArgumentException("返回类型参数只能为 JSONObject 或 JSONArray");
            }
        } else {
            throw new RequestFailedException("API 返回数据未含 data 或 result 字段: " + result);
        }
    }

    /**
     * 使用默认 bilibili 请求头获取 Bilibili 图片
     * @param url URL
     * @return 图片
     */
    public Optional<BufferedImage> getBilibiliImage(String url) {
        return getBilibiliImage(url, getBilibiliHeaders());
    }

    /**
     * 获取 Bilibili 图片
     * @param url URL
     * @param headers 请求头
     * @return 图片
     */
    public Optional<BufferedImage> getBilibiliImage(String url, Map<String, String> headers) {
        if (StringUtils.isEmpty(url)) {
            return Optional.empty();
        }

        return http.getBufferedImage(url, headers);
    }

    /**
     * 异步获取 Bilibili 图片
     * @param url URL
     * @return 图片
     */
    public CompletableFuture<Optional<BufferedImage>> asyncGetBilibiliImage(String url) {
        return asyncGetBilibiliImage(url, getBilibiliHeaders());
    }

    /**
     * 异步获取 Bilibili 图片
     * @param url URL
     * @param headers 请求头
     * @return 图片
     */
    public CompletableFuture<Optional<BufferedImage>> asyncGetBilibiliImage(String url, Map<String, String> headers) {
        if (StringUtils.isEmpty(url)) {
            return CompletableFuture.completedFuture(Optional.empty());
        }

        return http.asyncGetBufferedImage(url, headers);
    }

    /**
     * 批量异步获取 Bilibili 图片
     * @param urls URL 列表
     * @return 图片列表
     */
    public CompletableFuture<List<Optional<BufferedImage>>> asyncGetBilibiliImages(List<String> urls) {
        return asyncGetBilibiliImages(urls, getBilibiliHeaders());
    }

    /**
     * 批量异步获取 Bilibili 图片
     * @param urls URL 列表
     * @param headers 请求头
     * @return 图片列表
     */
    public CompletableFuture<List<Optional<BufferedImage>>> asyncGetBilibiliImages(List<String> urls, Map<String, String> headers) {
        if (CollectionUtils.isEmpty(urls)) {
            return CompletableFuture.completedFuture(Collections.emptyList());
        }

        List<CompletableFuture<Optional<BufferedImage>>> downloadPictureTasks = new ArrayList<>();

        for (String url : urls) {
            CompletableFuture<Optional<BufferedImage>> task = asyncGetBilibiliImage(url, headers)
                    .orTimeout(30, TimeUnit.SECONDS)
                    .exceptionally(throwable -> {
                        if (throwable instanceof TimeoutException) {
                            log.warn("从 {} 下载头像超时", url);
                        } else {
                            log.warn("从 {} 下载头像失败", url, throwable);
                        }
                        return Optional.empty();
                    });
            downloadPictureTasks.add(task);
        }

        return CompletableFuture.allOf(downloadPictureTasks.toArray(new CompletableFuture[0]))
                .thenApply(v -> downloadPictureTasks.stream()
                        .map(CompletableFuture::join)
                        .collect(Collectors.toList()));
    }

    /**
     * 获取 Bilibili Web Api 签名
     * @return Bilibili Web Api 签名
     */
    public WebSign generateBilibiliWebSign() {
        String api = BilibiliTicketUtil.getBilibiliTicketUrl(cookies.getBiliJct());
        JSONObject result = requestBilibiliApi(api, "POST", new HashMap<>(), new HashMap<>(), JSONObject.class);
        String ticket = result.getString("ticket");
        Integer ticketExpires = result.getInteger("created_at") + result.getInteger("ttl");

        String img = result.getJSONObject("nav").getString("img");
        String sub = result.getJSONObject("nav").getString("sub");
        String imgKey = img.substring(img.lastIndexOf("/") + 1, img.lastIndexOf("."));
        String subKey = sub.substring(sub.lastIndexOf("/") + 1, sub.lastIndexOf("."));

        sign = new WebSign(ticket, ticketExpires, imgKey, subKey);

        return sign;
    }

    /**
     * 获取 Cookies 中 buvid3 字段
     * @return buvid3 字段
     */
    public String getBuvid3() {
        String api = "https://api.bilibili.com/x/web-frontend/getbuvid";
        JSONObject result = requestBilibiliApi(api);
        return result.getString("buvid");
    }

    /**
     * 获取扫码登录信息
     * @return 扫码登录链接, 二维码 Token
     */
    public Pair<String, String> getQrCodeLoginInfo() {
        String api = "https://passport.bilibili.com/x/passport-login/web/qrcode/generate";
        JSONObject result = requestBilibiliApi(api);
        return Pair.of(result.getString("url"), result.getString("qrcode_key"));
    }

    /**
     * 获取扫码登录状态
     * @param token 二维码 Token
     * @return 是否登录成功，null 表示尚未扫码或已扫码待确认
     */
    public Boolean getQrCodeLoginStatus(String token) {
        String api = "https://passport.bilibili.com/x/passport-login/web/qrcode/poll?qrcode_key=" + token;

        ResponseEntity<String> response = http.getForEntity(api, getBilibiliHeaders());

        JSONObject body = response.getBody() == null ? null : JSON.parseObject(response.getBody());
        JSONObject data = body == null ? null : body.getJSONObject("data");
        Integer code = data == null ? null : data.getInteger("code");
        if (code == null) {
            log.warn("获取扫码登录接口状态码失败");
            return null;
        }

        if (code == 0) {
            Cookies loginCookies = parseLoginCookies(response.getHeaders().get(HttpHeaders.SET_COOKIE));
            if (StringUtils.isBlank(loginCookies.getSessData()) || StringUtils.isBlank(loginCookies.getBiliJct())) {
                log.error("扫码登录成功, 但未能解析出登录凭据, 原始接口返回结果: {}", body.toJSONString());
                return false;
            }

            try {
                loginCookies.setBuvid3(getBuvid3());
            } catch (Exception e) {
                log.warn("获取 buvid3 失败: {}", e.getMessage());
            }

            cookies = loginCookies;

            Path cookiePath = Path.of("data", "bilibili-cookies.json");
            try {
                Files.createDirectories(cookiePath.getParent());
                Files.writeString(cookiePath, JSON.toJSONString(cookies, JSONWriter.Feature.PrettyFormat), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            } catch (Exception e) {
                log.error("保存登录凭据文件失败", e);
            }

            return true;
        } else if (code == 86038) {
            return false;
        } else {
            return null;
        }
    }

    /**
     * 从扫码登录 Set-Cookie 响应头中解析登录凭据
     * @param setCookies Set-Cookie 响应头
     * @return 解析出的登录凭据
     */
    private Cookies parseLoginCookies(List<String> setCookies) {
        Cookies loginCookies = new Cookies();
        if (CollectionUtils.isEmpty(setCookies)) {
            return loginCookies;
        }

        for (String header : setCookies) {
            if (StringUtils.isBlank(header)) {
                continue;
            }

            String pair = header.split(";", 2)[0].strip();
            int equals = pair.indexOf('=');
            if (equals <= 0) {
                continue;
            }

            String name = pair.substring(0, equals).strip();
            String value = pair.substring(equals + 1).strip();
            if (StringUtils.isBlank(value)) {
                continue;
            }

            switch (name) {
                case "SESSDATA" -> loginCookies.setSessData(value);
                case "bili_jct" -> loginCookies.setBiliJct(value);
                case "DedeUserID" -> loginCookies.setDedeUserId(value);
                case "DedeUserID__ckMd5" -> loginCookies.setDedeUserIdCkMd5(value);
                case "sid" -> loginCookies.setSid(value);
            }
        }

        return loginCookies;
    }

    /**
     * 获取登录账号 UID
     * @return 登录账号 UID
     */
    public String getLoginUid() {
        String api = "https://api.bilibili.com/x/space/v2/myinfo";
        JSONObject result = requestBilibiliApi(api);
        JSONObject profile = result.getJSONObject("profile");
        return profile.getString("mid");
    }

    /**
     * 根据 UID 获取 UP 主信息
     * @param uid UID
     * @return UP 主信息
     */
    public Up getUpInfoByUid(@NonNull String uid) {
        return upInfoByUidCache.get(uid).orElseGet(() -> {
            String api = "https://api.live.bilibili.com/live_user/v1/Master/info?uid=" + uid;
            JSONObject result = requestBilibiliApi(api);

            JSONObject info = result.getJSONObject("info");
            String roomId = result.getString("room_id");
            Up up = new Up(uid, info.getString("uname"), "0".equals(roomId) ? null : roomId, info.getString("face"));
            upInfoByUidCache.put(uid, up);
            return up;
        });
    }

    /**
     * 根据房间号获取 UP 主信息
     * @param roomId 房间号
     * @return UP 主信息
     */
    public Up getUpInfoByRoomId(@NonNull String roomId) {
        if ("0".equals(roomId)) {
            throw new IllegalArgumentException("房间号不能为 0");
        }

        return upInfoByRoomIdCache.get(roomId).orElseGet(() -> {
            String api = "https://api.live.bilibili.com/room/v1/Room/get_info?room_id=" + roomId;
            JSONObject result = requestBilibiliApi(api);
            Up up = getUpInfoByUid(result.getString("uid"));
            upInfoByRoomIdCache.put(roomId, up);
            return up;
        });
    }

    /**
     * 根据 UID 获取 UP 主昵称
     * @param uid UID
     * @return UP 主昵称
     */
    public Optional<String> getUnameByUid(@NonNull String uid) {
        try {
            return Optional.ofNullable(getUpInfoByUid(uid).getUname());
        } catch (Exception e) {
            log.error("获取昵称失败", e);
            return Optional.empty();
        }
    }

    /**
     * 根据 UID 获取 UP 主房间号
     * @param uid UID
     * @return UP 主房间号
     */
    public Optional<String> getRoomIdByUid(@NonNull String uid) {
        try {
            return Optional.ofNullable(getUpInfoByUid(uid).getRoomId());
        } catch (Exception e) {
            log.error("获取房间号失败", e);
            return Optional.empty();
        }
    }

    /**
     * 根据 UID 获取 UP 主头像
     * @param uid UID
     * @return UP 主头像
     */
    public Optional<String> getFaceByUid(@NonNull String uid) {
        try {
            return Optional.ofNullable(getUpInfoByUid(uid).getFace());
        } catch (Exception e) {
            log.error("获取头像失败", e);
            return Optional.empty();
        }
    }

    /**
     * 获取直播间连接信息
     * @param roomId 房间号
     * @return 直播间连接信息
     */
    public ConnectInfo getLiveRoomConnectInfo(@NonNull String roomId) {
        Map<String, Object> params = new HashMap<>();
        params.put("id", roomId);

        String api = "https://api.live.bilibili.com/xlive/web-room/v1/index/getDanmuInfo" + BilibiliWbiUtil.getWbiSign(params, sign.getImgKey(), sign.getSubKey());
        JSONObject result = requestBilibiliApi(api);

        String token = result.getString("token");
        List<ConnectAddress> addresses = result.getJSONArray("host_list").toJavaList(ConnectAddress.class);
        return new ConnectInfo(token, addresses);
    }

    /**
     * 直播间 Web 心跳包
     * @param roomId 房间号
     */
    public void liveRoomHeartbeat(@NonNull String roomId) {
        String api = "https://live-trace.bilibili.com/xlive/rdata-interface/v1/heartbeat/webHeartBeat?pf=web&hb=";
        String hbParam = Base64.getEncoder().encodeToString(("60|" + roomId + "|1|0").getBytes(StandardCharsets.UTF_8));
        asyncRequestBilibiliApi(api + hbParam).whenComplete((response, exception) -> {
            if (exception != null) {
                boolean isTimeoutException = Stream.iterate(exception, Objects::nonNull, Throwable::getCause)
                        .anyMatch(throwable -> throwable instanceof TimeoutException || throwable instanceof SocketTimeoutException);
                if (isTimeoutException) {
                    log.warn("直播间 {} 发送 Web 心跳包超时", roomId);
                } else {
                    log.error("直播间 {} 发送 Web 心跳包异常", roomId, exception);
                }
            }
        });
    }

    /**
     * 获取直播间最新弹幕
     * @param roomId 房间号
     * @return 最新弹幕列表
     */
    public List<Danmu> getLiveRoomLatestDanmus(@NonNull String roomId) {
        List<Danmu> danmus = new ArrayList<>();

        String api = "https://api.live.bilibili.com/xlive/web-room/v1/dM/gethistory?roomid=" + roomId;
        JSONObject result = requestBilibiliApi(api);

        JSONArray messages = result.getJSONArray("room");
        for (JSONObject message : messages.toList(JSONObject.class)) {
            try {
                JSONObject userInfo = message.getJSONObject("user");
                JSONObject baseInfo = userInfo.getJSONObject("base");

                if (baseInfo == null) {
                    continue;
                }

                String uid = userInfo.getString("uid");
                String uname = baseInfo.getString("name");
                String face = baseInfo.getString("face");

                JSONArray fansMedalInfo = message.getJSONArray("medal");
                FansMedal fansMedal = null;
                if (CollectionUtils.isNotEmpty(fansMedalInfo)) {
                    String fansMedalUid = fansMedalInfo.getString(12);
                    String fansMedalUname = fansMedalInfo.getString(2);
                    String fansMedalRoomId = fansMedalInfo.getString(3);
                    String fansMedalName = fansMedalInfo.getString(1);
                    Integer fansMedalLevel = fansMedalInfo.getInteger(0);
                    Boolean fansMedalLighted = fansMedalInfo.getInteger(11) == 1;
                    fansMedal = new FansMedal(fansMedalUid, fansMedalUname, fansMedalRoomId, fansMedalName, fansMedalLevel, fansMedalLighted);
                }

                JSONObject guardInfo = userInfo.getJSONObject("medal");
                Guard guard = (guardInfo != null && guardInfo.getInteger("guard_level") != 0)
                        ? new Guard(guardInfo.getInteger("guard_level"), guardInfo.getString("guard_icon"))
                        : null;

                Integer honorLevel = message.getInteger("wealth_level");

                BilibiliUserInfo sender = new BilibiliUserInfo(uid, uname, face, fansMedal, guard, honorLevel);

                UserInfo reply = null;
                JSONObject replyInfo = message.getJSONObject("reply");
                String replyUid = replyInfo.getString("reply_mid");
                if (!"0".equals(replyUid)) {
                    String replyUname = replyInfo.getString("reply_uname");
                    reply = new UserInfo(replyUid, replyUname);
                }

                String content = message.getString("text");

                Instant timestamp = LocalDateTime.parse(message.getString("timeline"), formatter)
                        .atZone(ZoneId.systemDefault())
                        .toInstant();

                Integer type = message.getInteger("dm_type");
                if (type == 0) {
                    // 普通弹幕
                    List<BilibiliEmojiInfo> emojis = new ArrayList<>();
                    String contentText = content;
                    JSONObject emojiInfos = message.getJSONObject("emots");
                    if (emojiInfos != null) {
                        for (String emojiName: emojiInfos.keySet()) {
                            contentText = contentText.replace(emojiName, "");

                            JSONObject emojiInfo = emojiInfos.getJSONObject(emojiName);
                            String emojiId = emojiInfo.getString("emoticon_unique");
                            String emojiUrl = emojiInfo.getString("url");
                            Integer emojiWidth = emojiInfo.getInteger("width");
                            Integer emojiHeight = emojiInfo.getInteger("height");
                            Integer emojiCount = emojiInfo.getInteger("count");
                            BilibiliEmojiInfo emoji = new BilibiliEmojiInfo(emojiId, emojiName, emojiUrl, emojiWidth, emojiHeight, emojiCount);
                            emojis.add(emoji);
                        }
                    }

                    Danmu danmu = new Danmu(DanmuType.NORMAL, sender, reply, content, contentText, emojis, timestamp);
                    danmus.add(danmu);
                } else if (type == 1) {
                    // 表情弹幕
                    List<BilibiliEmojiInfo> emojis = new ArrayList<>();
                    JSONObject emojiInfo = message.getJSONObject("emoticon");

                    String emojiId = emojiInfo.getString("emoticon_unique");
                    String emojiName = emojiInfo.getString("text");
                    String emojiUrl = emojiInfo.getString("url");
                    Integer emojiWidth = emojiInfo.getInteger("width");
                    Integer emojiHeight = emojiInfo.getInteger("height");
                    BilibiliEmojiInfo emoji = new BilibiliEmojiInfo(emojiId, emojiName, emojiUrl, emojiWidth, emojiHeight);
                    emojis.add(emoji);

                    Danmu danmu = new Danmu(DanmuType.EMOJI, sender, reply, content, "", emojis, timestamp);
                    danmus.add(danmu);
                } else {
                    log.warn("未处理的弹幕类型: {}, 内容: {}", type, message.toJSONString());
                }
            } catch (Exception e) {
                log.error("读取弹幕信息异常, 原始接口返回结果: {}", message.toJSONString(), e);
            }
        }

        return danmus;
    }

    /**
     * 获取礼物信息
     * @return 礼物信息列表
     */
    public List<Gift> getGiftInfos() {
        List<Gift> gifts = new ArrayList<>();

        String api = "https://api.live.bilibili.com/xlive/web-room/v1/giftPanel/roomGiftConfig?platform=pc";
        JSONObject result = requestBilibiliApi(api);

        JSONArray giftInfos = result.getJSONObject("global_gift").getJSONArray("list");
        for (JSONObject giftInfo: giftInfos.toList(JSONObject.class)) {
            String giftId = giftInfo.getString("id");
            String giftName = giftInfo.getString("name");
            double giftPrice = MathUtil.divide(giftInfo.getInteger("price"), 1000.0);
            String giftUrl = giftInfo.getString("img_basic");
            gifts.add(new Gift(giftId, giftName, giftPrice, giftUrl));
        }

        return gifts;
    }

    /**
     * 根据礼物 ID 获取礼物信息
     * @param giftId 礼物 ID
     * @return 礼物信息
     */
    public Optional<Gift> getGiftInfo(@NonNull String giftId) {
        return giftCache.get(giftId).or(() -> {
            Map<String, Gift> gifts = getGiftInfos().stream()
                    .filter(gift -> gift.getId() != null)
                    .collect(Collectors.toMap(Gift::getId, gift -> gift));
            giftCache.putAll(gifts);
            return Optional.ofNullable(gifts.get(giftId));
        });
    }

    /**
     * 获取大航海信息
     * @return 大航海信息
     */
    public Map<String, String> getGuardInfos() {
        Map<String, String> guards = new HashMap<>();

        String api = "https://api.live.bilibili.com/xlive/web-room/v1/giftPanel/roomGiftConfig?platform=pc";
        JSONObject result = requestBilibiliApi(api);

        JSONArray guardInfos = result.getJSONArray("guard_resources");
        for (JSONObject guardInfo: guardInfos.toList(JSONObject.class)) {
            guards.put(guardInfo.getString("name"), guardInfo.getString("img"));
        }

        return guards;
    }

    /**
     * 根据大航海类型获取图标
     * @param type 大航海类型
     * @return 大航海图标
     */
    public Optional<String> getGuardIcon(@NonNull String type) {
        return guardCache.get(type).or(() -> {
            Map<String, String> guards = getGuardInfos();
            guards.entrySet().removeIf(guard -> guard.getKey() == null || guard.getValue() == null);
            guardCache.putAll(guards);
            return Optional.ofNullable(guards.get(type));
        });
    }

    /**
     * 根据 UID 集合批量获取直播间信息
     * @param uids UID 集合
     * @return 直播间信息映射
     */
    public Map<String, Room> getLiveInfoByUids(Set<String> uids) {
        Map<String, Room> rooms = new HashMap<>();

        if (uids.size() == 1) {
            String uid = uids.iterator().next();
            Optional<String> optionalRoomId = getRoomIdByUid(uid);
            if (optionalRoomId.isPresent()) {
                Room room = getLiveInfoByRoomId(optionalRoomId.get());
                room.setUname(getUnameByUid(uid).orElseThrow());
                room.setFace(getFaceByUid(uid).orElseThrow());
                rooms.put(uid, room);
            }
            return rooms;
        }

        String api = "https://api.live.bilibili.com/room/v1/Room/get_status_info_by_uids?uids[]=";
        List<List<String>> uidLists = ListUtils.partition(new ArrayList<>(uids), 100);
        for (List<String> uidList : uidLists) {
            String url = api + String.join("&uids[]=", uidList);
            Map<String, String> headers = getBilibiliHeaders();
            JSONObject result = executeWithRetry(() -> {
                JSONObject response = doRequestBilibiliApi(url, "GET", headers, new HashMap<>(), JSONObject.class);
                if (response == null) {
                    throw new RetryRequestedException("批量获取直播间信息接口返回空数据");
                }
                return response;
            });

            for (String uid : result.keySet()) {
                JSONObject roomInfo = result.getJSONObject(uid);

                String uname = roomInfo.getString("uname");
                String roomId = roomInfo.getString("room_id");
                String face = roomInfo.getString("face");
                Integer liveStatus = roomInfo.getInteger("live_status");
                Long liveStartTime = roomInfo.getLong("live_time") * 1000;
                String title = roomInfo.getString("title");
                String cover = roomInfo.getString("cover_from_user");
                String parentAreaName = roomInfo.getString("area_v2_parent_name");
                String areaName = roomInfo.getString("area_v2_name");

                Room room = new Room(uid, uname, roomId, face, liveStatus, liveStartTime, title, cover, parentAreaName, areaName);
                rooms.put(uid, room);
            }
        }

        return rooms;
    }

    /**
     * 根据 UID 列表批量获取用户信息
     * @param uids UID 集合
     * @return 用户信息列表
     */
    public Map<String, UserInfo> getUserInfoByUids(Set<String> uids) {
        if (CollectionUtils.isEmpty(uids)) {
            return new HashMap<>();
        }

        Map<String, UserInfo> infos = new HashMap<>();
        for (List<String> part : ListUtils.partition(new ArrayList<>(uids), 50)) {
            String api = "https://api.vc.bilibili.com/account/v1/user/cards?uids=" + String.join(",", part);
            JSONArray results = requestBilibiliApiForArray(api);
            for (JSONObject info : results.toList(JSONObject.class)) {
                String uid = info.getString("mid");
                infos.put(uid, new UserInfo(uid, info.getString("name"), info.getString("face")));
            }
        }

        return infos;
    }

    /**
     * 根据房间号获取直播间信息，该接口无昵称及头像信息
     * @param roomId 房间号
     * @return 直播间信息
     */
    public Room getLiveInfoByRoomId(@NonNull String roomId) {
        if ("0".equals(roomId)) {
            throw new IllegalArgumentException("房间号不能为 0");
        }

        String api = "https://api.live.bilibili.com/room/v1/Room/get_info?room_id=" + roomId;
        JSONObject result = requestBilibiliApi(api);

        String uid = result.getString("uid");
        String realRoomId = result.getString("room_id");
        Integer liveStatus = result.getInteger("live_status");

        long liveStartTime = 0L;
        if (liveStatus == 1) {
            liveStartTime = LocalDateTime.parse(result.getString("live_time"), formatter)
                    .atZone(ZoneId.systemDefault())
                    .toInstant().toEpochMilli();
        }

        String title = result.getString("title");
        String cover = result.getString("user_cover");
        String parentAreaName = result.getString("parent_area_name");
        String areaName = result.getString("area_name");

        return new Room(uid, null, realRoomId, liveStatus, liveStartTime, title, cover, parentAreaName, areaName);
    }

    /**
     * 获取最新动态列表
     * @return 最新动态列表
     */
    public List<Dynamic> getDynamicUpdateList() {
        String api = "https://api.bilibili.com/x/polymer/web-dynamic/v1/feed/all?features=itemOpusStyle,listOnlyfans,opusBigCover,onlyfansVote,decorationCard,onlyfansAssetsV2,forwardListHidden,ugcDelete,onlyfansQaCard,commentsNewVersion";
        JSONObject result = requestBilibiliApi(api);

        try {
            return result.getJSONArray("items").toList(Dynamic.class);
        } catch (Exception e) {
            log.error("获取动态更新列表失败, 原始接口返回内容: {}", result.toJSONString(), e);
            return Collections.emptyList();
        }
    }

    /**
     * 获取关注的 UP 主列表，该接口无房间号信息
     * @param selfUid 自身 UID
     * @return 关注的 UP 主列表
     */
    public List<Up> getFollowingUps(String selfUid) {
        List<Up> ups = new ArrayList<>();

        int page = 1;

        while(true) {
            String api = "https://api.bilibili.com/x/relation/followings?vmid=" + selfUid + "&pn=" + page + "&ps=50";
            JSONObject result = requestBilibiliApi(api);

            JSONArray followings = result.getJSONArray("list");
            for (JSONObject following : followings.toList(JSONObject.class)) {
                String uid = following.getString("mid");
                String uname = following.getString("uname");
                String face = following.getString("face");
                ups.add(new Up(uid, uname, null, face));
            }

            if (followings.size() < 50) {
                break;
            }

            page++;
        }

        return ups;
    }

    /**
     * 关注 UP 主
     * @param uid 要关注的 UP 主 UID
     */
    public void followUp(String uid) {
        String api = "https://api.bilibili.com/x/relation/modify";

        Map<String, Object> params = new HashMap<>();
        params.put("fid", uid);
        params.put("act", 1);
        params.put("re_src", 11);
        params.put("csrf", cookies.getBiliJct());

        try {
            requestBilibiliApi(api, params);
        } catch (RequestFailedException e) {
            if (!e.getMessage().startsWith("API 返回数据未含 data 或 result 字段")) {
                throw e;
            }
        }
    }

    /**
     * 获取粉丝数
     * @param uid UID
     * @return 粉丝数
     */
    public int getFansCount(String uid) {
        String api = "https://api.live.bilibili.com/live_user/v1/Master/info?uid=" + uid;
        JSONObject result = requestBilibiliApi(api);

        return result.getIntValue("follower_num");
    }

    /**
     * 获取粉丝团数(点亮粉丝勋章的粉丝数)
     * @param uid UID
     * @return 粉丝团数(点亮粉丝勋章的粉丝数)
     */
    public int getFansMedalCount(String uid) {
        String api = "https://api.live.bilibili.com/xlive/web-room/v1/index/getDanmuMedalAnchorInfo?ruid=" + uid;
        JSONObject result = requestBilibiliApi(api);

        return result.getIntValue("fans_club_count");
    }

    /**
     * 获取大航海数
     * @param uid UID
     * @param roomId 房间号
     * @return 大航海数
     */
    public int getGuardCount(String uid, String roomId) {
        String api = "https://api.live.bilibili.com/xlive/app-room/v2/guardTab/topListNew?roomid=" + roomId + "&page=1&ruid=" + uid + "&page_size=20&typ=5&platform=web";
        JSONObject result = requestBilibiliApi(api);

        JSONObject info = result.getJSONObject("info");
        return info.getIntValue("num");
    }
}
