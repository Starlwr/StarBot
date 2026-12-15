package com.starlwr.bot.bilibili.report;

import com.alibaba.fastjson2.JSONObject;
import com.huaban.analysis.jieba.SegToken;
import com.starlwr.bot.bilibili.api.BilibiliApiService;
import com.starlwr.bot.bilibili.api.model.Room;
import com.starlwr.bot.bilibili.api.model.Up;
import com.starlwr.bot.bilibili.cache.BilibiliProfileCache;
import com.starlwr.bot.bilibili.config.StarBotBilibiliProperties;
import com.starlwr.bot.bilibili.live.gift.GuardOperateType;
import com.starlwr.bot.bilibili.live.gift.GuardType;
import com.starlwr.bot.core.config.StarBotCoreProperties;
import com.starlwr.bot.core.event.model.LivePlatform;
import com.starlwr.bot.core.live.LiveDataService;
import com.starlwr.bot.core.painter.ChartPainter;
import com.starlwr.bot.core.painter.CommonPainter;
import com.starlwr.bot.core.painter.FontService;
import com.starlwr.bot.core.painter.StarBotCommonPainterFactory;
import com.starlwr.bot.core.painter.TextWithStyle;
import com.starlwr.bot.core.painter.WordCloudPainter;
import com.starlwr.bot.core.util.ImageUtil;
import com.starlwr.bot.core.util.StringUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.ListUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.ResourceLoader;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Bilibili 直播报告绘图器
 */
@Slf4j
public class BilibiliLiveReportPainter {
    private static final String MISSING_UNAME = "昵称获取失败";

    private final StarBotCoreProperties coreProperties;

    private final StarBotBilibiliProperties bilibiliProperties;

    private final BilibiliApiService bilibili;

    private final BilibiliProfileCache profileCache;

    private final LiveDataService liveDataService;

    private final BilibiliWordCloudService wordCloudService;

    private final Up up;

    private final BilibiliLiveReportConfig config;

    private final ResourceLoader resourceLoader;

    private final CommonPainter painter;

    private final Font font;

    private final int WIDTH = 1000;

    private final int MARGIN = 50;

    private final int CHART_WIDTH = WIDTH - MARGIN * 2;

    private final Color COLOR_DEEP_PURPLE = new Color(121, 86, 237);

    private final Color COLOR_MIDDLE_PURPLE = new Color(176, 164, 227);

    private final Color COLOR_LIGHT_PURPLE = new Color(233, 231, 239);

    private final Color COLOR_GUARD_GOVERNOR = new Color(220, 20, 60);

    private final Color COLOR_GUARD_COMMANDER = new Color(255, 0, 255);

    private final Color COLOR_GUARD_CAPTAIN = new Color(0, 191, 255);

    private final Color COLOR_GUARD_ACTIVATION = new Color(229, 72, 77);

    private final Color COLOR_GUARD_RENEWAL = new Color(22, 119, 255);

    private final Color COLOR_PINK = new Color(251, 114, 153);

    private final DateTimeFormatter formatter = DateTimeFormatter.ofPattern("MM/dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private final Map<String, Runnable> drawMethods = Map.of(
            "basicInfo", this::drawBasicInfo,
            "changeInfo", this::drawChangeInfo,
            "danmuAnalysis", this::drawDanmuAnalysis,
            "boxAnalysis", this::drawBoxAnalysis,
            "giftAnalysis", this::drawGiftAnalysis,
            "superChatAnalysis", this::drawSuperChatAnalysis,
            "guardAnalysis", this::drawGuardAnalysis,
            "enterRoomAnalysis", this::drawEnterRoomAnalysis
    );

    public BilibiliLiveReportPainter(StarBotCoreProperties coreProperties, StarBotBilibiliProperties bilibiliProperties, FontService fontService, BilibiliApiService bilibili, BilibiliProfileCache profileCache, StarBotCommonPainterFactory factory, LiveDataService liveDataService, BilibiliWordCloudService wordCloudService, Up up, BilibiliLiveReportConfig config) {
        this.coreProperties = coreProperties;
        this.bilibiliProperties = bilibiliProperties;
        this.bilibili = bilibili;
        this.profileCache = profileCache;
        this.liveDataService = liveDataService;
        this.wordCloudService = wordCloudService;
        this.up = up;
        this.config = config;

        this.resourceLoader = new DefaultResourceLoader(getClass().getClassLoader());
        this.painter = factory.create(WIDTH, 5000, true);
        this.font = fontService.parseFont("内置").map(f -> f.deriveFont(Font.PLAIN, 25)).orElse(new Font(Font.SANS_SERIF, Font.PLAIN, 25));

        config.getSequence().removeIf(part -> {
            boolean isUnsupportedModule = !drawMethods.containsKey(part);
            if (isUnsupportedModule) {
                log.warn("已移除不支持的直播报告模块：{}", part);
            }
            return isUnsupportedModule;
        });
    }

    /**
     * 根据给定直播报告配置生成直播报告图片
     * @return 直播报告图片的 Base64 字符串
     */
    public Optional<String> paint() {
        return paint(null);
    }

    /**
     * 根据给定直播报告配置生成直播报告图片
     * @param path 图片保存路径
     * @return 直播报告图片的 Base64 字符串
     */
    public Optional<String> paint(String path) {
        try {
            drawLogo();

            List<String> sequence = new ArrayList<>();
            sequence.add("basicInfo");
            sequence.addAll(config.getSequence());
            for (String part : sequence) {
                drawMethods.get(part).run();
            }

            drawBottom();
            drawBackground();
        } catch (Exception e) {
            log.error("绘制 {}（UID：{}，房间号：{}）的直播报告图片失败", up.getUname(), up.getUid(), up.getRoomIdString(), e);
            return Optional.empty();
        }

        if (StringUtils.isBlank(path)) {
            return this.painter.base64();
        } else {
            return this.painter.saveAndGetBase64(path);
        }
    }

    /**
     * 绘制 StarBot Logo
     */
    private void drawLogo() {
        if (coreProperties.getPaint().isDrawLogo()) {
            try (InputStream input = resourceLoader.getResource("classpath:logo.png").getInputStream()) {
                BufferedImage logo = ImageIO.read(input);
                this.painter.drawImage(logo, new Point(200, 55)).setPos(MARGIN, 275);
            } catch (IOException e) {
                log.error("加载 StarBot Logo 失败", e);
            }
        } else {
            this.painter.setPos(MARGIN, 50);
        }
    }

    /**
     * 绘制基础信息模块
     */
    private void drawBasicInfo() {
        if (!config.isEnableBasicInfo()) {
            return;
        }

        // 基础信息
        List<String> infoLines = new ArrayList<>();
        infoLines.add(up.getUname() + "(" + up.getRoomIdString() + ")");

        String liveArea = "";
        String liveTitle = "";
        String liveTime = "";

        // 房间信息
        if (config.isShowLiveArea() || config.isShowLiveTitle()) {
            try {
                Room room = bilibili.getLiveInfoByRoomId(up.getRoomId());
                liveArea = room.getAreaName();
                liveTitle = room.getTitle();
            } catch (Exception e) {
                log.error("获取 {}（UID：{}，房间号：{}）的直播信息失败", up.getUname(), up.getUid(), up.getRoomIdString(), e);
            }
        }

        // 直播时长
        if (config.isShowLiveTime()) {
            Optional<Long> optionalStartTime = liveDataService.getLiveStartTime(LivePlatform.BILIBILI.getName(), up.getUid());
            Optional<Long> optionalEndTime = liveDataService.getLiveEndTime(LivePlatform.BILIBILI.getName(), up.getUid());
            String startTime = "?";
            String endTime = "?";
            if (optionalStartTime.isPresent()) {
                startTime = formatter.format(Instant.ofEpochMilli(optionalStartTime.get()));
            }
            if (optionalEndTime.isPresent()) {
                endTime = formatter.format(Instant.ofEpochMilli(optionalEndTime.get()));
            }

            long hours;
            long minutes;
            long seconds;
            String time = "";
            if (optionalStartTime.isPresent() && optionalEndTime.isPresent()) {
                long duration = (optionalEndTime.get() - optionalStartTime.get()) / 1000;
                hours = duration / 3600;
                minutes = (duration % 3600) / 60;
                seconds = duration % 60;
                if (hours > 0) {
                    time += hours + " 时 ";
                }
                if (minutes > 0) {
                    time += minutes + " 分 ";
                }
                if (seconds > 0) {
                    time += seconds + " 秒";
                }
                time = time.strip();
            }

            if (StringUtils.isBlank(time)) {
                liveTime = startTime + " ~ " + endTime;
            } else {
                liveTime = startTime + " ~ " + endTime + " (" + time + ")";
            }
        }

        // 组织文字内容
        if (config.isShowLiveArea() && config.isShowLiveTime()) {
            if (StringUtils.isBlank(liveArea)) {
                infoLines.add(liveTime);
            } else {
                infoLines.add(liveArea + "  |  " + liveTime);
            }
        } else {
            if (config.isShowLiveArea() && StringUtils.isNotBlank(liveArea)) {
                infoLines.add(liveArea);
            }
            if (config.isShowLiveTime()) {
                infoLines.add(liveTime);
            }
        }

        if (config.isShowLiveTitle() && StringUtils.isNotBlank(liveTitle)) {
            infoLines.add(liveTitle);
        }

        // 计算最大宽度
        int maxWidth = 0;
        for (int i = 0; i < infoLines.size(); i++) {
            String line = infoLines.get(i);
            Pair<Integer, Integer> size;
            if (i == 0) {
                size = this.painter.getStringWidthAndHeight(line, CommonPainter.TEXT_FONT_SIZE);
            } else {
                size = this.painter.getStringWidthAndHeight(line, CommonPainter.TIP_FONT_SIZE);
            }
            maxWidth = Math.max(maxWidth, size.getLeft());
        }
        maxWidth = maxWidth + 150;
        int marginX = Math.max(MARGIN, (this.painter.getWidth() - maxWidth) / 2);

        // 绘制头像
        int faceSize = 125;
        Point facePoint = new Point(marginX, this.painter.getY());
        Optional<BufferedImage> optionalFace = bilibili.getBilibiliImage(up.getFace());
        optionalFace.ifPresent(face -> this.painter.drawImage(ImageUtil.maskToCircle(ImageUtil.resize(face, faceSize, faceSize)), facePoint));

        // 绘制文字
        int textHeight = 30 + 25 * (infoLines.size() - 1);
        int lineMargin = (faceSize - textHeight) / (infoLines.size() - 1);
        for (int i = 0; i < infoLines.size(); i++) {
            String text = infoLines.get(i);
            if (i == 0) {
                this.painter.drawText(text, new Point(marginX + faceSize + 25, this.painter.getY()));
            } else {
                this.painter.drawTip(text, new Point(marginX + faceSize + 25, this.painter.getY() + 5 + i * (25 + lineMargin)));
            }
        }

        this.painter.setPos(MARGIN, this.painter.getY() + faceSize + 50);
    }

    /**
     * 绘制模块标题
     * @param title 模块标题
     */
    private void drawTitle(String title) {
        Pair<Integer, Integer> size = this.painter.getStringWidthAndHeight(title, CommonPainter.CHAPTER_FONT_SIZE);

        List<Point> lightPoints = new ArrayList<>();
        lightPoints.add(new Point(this.painter.getX(), this.painter.getY() + 8));
        lightPoints.add(new Point(this.painter.getX() + size.getLeft() + 48, this.painter.getY() + 8));
        lightPoints.add(new Point(this.painter.getX() + size.getLeft() + 64, this.painter.getY() + size.getRight() + 16));
        lightPoints.add(new Point(this.painter.getX(), this.painter.getY() + size.getRight() + 16));
        this.painter.drawPolygon(lightPoints, COLOR_LIGHT_PURPLE);

        List<Point> deepPoints = new ArrayList<>();
        deepPoints.add(new Point(this.painter.getX(), this.painter.getY()));
        deepPoints.add(new Point(this.painter.getX() + size.getLeft() + 32, this.painter.getY()));
        deepPoints.add(new Point(this.painter.getX() + size.getLeft() + 48, this.painter.getY() + size.getRight() + 16));
        deepPoints.add(new Point(this.painter.getX(), this.painter.getY() + size.getRight() + 16));
        this.painter.drawPolygon(deepPoints, COLOR_MIDDLE_PURPLE);

        this.painter.drawRectangle(this.painter.getX(), this.painter.getY() + size.getRight() + 12, this.painter.getWidth() - MARGIN * 2, 4, COLOR_LIGHT_PURPLE);

        this.painter.drawChapter(title, new Point(this.painter.getX() + 16, this.painter.getY() + 8));
        this.painter.setPos(MARGIN, this.painter.getY() + size.getRight() + 50);
    }

    /**
     * 绘制模块标题及提示文字
     *
     * @param title 模块标题
     * @param text  提示文字
     */
    private void drawTitle(String title, String text) {
        int lineY = this.painter.getY() + this.painter.getStringWidthAndHeight(title, CommonPainter.SECTION_FONT_SIZE).getRight() + 12;
        drawTitle(title);

        if (StringUtils.isNotBlank(text)) {
            Pair<Integer, Integer> textSize = this.painter.getStringWidthAndHeight(text, CommonPainter.TEXT_FONT_SIZE);
            int textX = this.painter.getWidth() - MARGIN * 2 - textSize.getLeft();
            int textY = lineY - textSize.getRight() - 5;
            this.painter.drawText(text, COLOR_DEEP_PURPLE, new Point(textX, textY));
        }
    }

    /**
     * 绘制模块标题及含格式提示文字
     *
     * @param title 模块标题
     * @param texts  提示文字列表
     */
    private void drawTitle(String title, List<TextWithStyle> texts) {
        int lineY = this.painter.getY() + this.painter.getStringWidthAndHeight(title, CommonPainter.SECTION_FONT_SIZE).getRight() + 12;
        drawTitle(title);

        String allText = texts.stream().map(TextWithStyle::getText).collect(Collectors.joining());
        if (StringUtils.isNotBlank(allText)) {
            Pair<Integer, Integer> textSize = this.painter.getStringWidthAndHeight(allText, CommonPainter.TEXT_FONT_SIZE);
            int textX = this.painter.getWidth() - MARGIN * 2 - textSize.getLeft();
            int textY = lineY - textSize.getRight() - 5;
            this.painter.drawTextWithStyle(texts, new Point(textX, textY));
        }
    }

    /**
     * 绘制小节标题
     * @param title 小节标题
     */
    private void drawSection(String title) {
        this.painter.drawTextWithStyle(Arrays.asList(new TextWithStyle("➤  ", CommonPainter.SECTION_FONT_SIZE, COLOR_DEEP_PURPLE), new TextWithStyle(title, CommonPainter.SECTION_FONT_SIZE, Color.BLACK)));
        this.painter.setPos(this.painter.getX(), this.painter.getY() + this.painter.getRowSpace());
    }

    /**
     * 绘制数据变动行
     *
     * @param name   数据名称
     * @param before 变动前数据
     * @param after  变动后数据
     */
    private void drawChangeLine(String name, Integer before, Integer after) {
        int diff = 0;
        if (before != null && after != null) {
            diff = after - before;
        }

        String beforeText = before != null ? String.valueOf(before) : "?";
        String afterText = after != null ? String.valueOf(after) : "?";

        String diffText;
        Color diffColor;
        if (diff > 0) {
            diffText = "(+" + diff + ")";
            diffColor = Color.RED;
        } else if (diff < 0) {
            diffText = "(" + diff + ")";
            diffColor = Color.GREEN;
        } else {
            diffText = "(+0)";
            diffColor = Color.GRAY;
        }

        List<TextWithStyle> texts = new ArrayList<>();
        texts.add(new TextWithStyle(name + ": " + beforeText + " → " + afterText + " ", CommonPainter.TEXT_FONT_SIZE, Color.BLACK));
        texts.add(new TextWithStyle(diffText, CommonPainter.TEXT_FONT_SIZE, diffColor));
        this.painter.drawTextWithStyle(texts);
    }

    /**
     * 绘制数据变动模块（粉丝、粉丝团、大航海）
     */
    private void drawChangeInfo() {
        if (!config.isEnableChangeInfo()) {
            return;
        }

        drawTitle("数据变动");

        String platform = LivePlatform.BILIBILI.getName();
        String uid = String.valueOf(up.getUid());

        Integer beforeFansCount = liveDataService.getCustomObject(Integer.class, platform, "BeforeFansCount", uid).orElse(null);
        Integer afterFansCount = liveDataService.getCustomObject(Integer.class, platform, "AfterFansCount", uid).orElse(null);
        Integer beforeFansMedalCount = liveDataService.getCustomObject(Integer.class, platform, "BeforeFansMedalCount", uid).orElse(null);
        Integer afterFansMedalCount = liveDataService.getCustomObject(Integer.class, platform, "AfterFansMedalCount", uid).orElse(null);
        Integer beforeGuardCount = liveDataService.getCustomObject(Integer.class, platform, "BeforeGuardCount", uid).orElse(null);
        Integer afterGuardCount = liveDataService.getCustomObject(Integer.class, platform, "AfterGuardCount", uid).orElse(null);

        if (config.isShowFansChange()) {
            drawChangeLine("粉丝", beforeFansCount, afterFansCount);
        }
        if (config.isShowFansMedalChange()) {
            drawChangeLine("粉丝团", beforeFansMedalCount, afterFansMedalCount);
        }
        if (config.isShowGuardChange()) {
            drawChangeLine("大航海", beforeGuardCount, afterGuardCount);
        }

        this.painter.setPos(MARGIN, this.painter.getY() + 25);
    }

    /**
     * 加载默认 B 站头像
     */
    private BufferedImage loadDefaultFace() {
        try {
            return ImageIO.read(resourceLoader.getResource("classpath:images/common/face.png").getInputStream());
        } catch (Exception e) {
            log.error("加载默认 B 站头像失败", e);
            return null;
        }
    }

    /**
     * 绘制发送者排行榜
     *
     * @param sectionTitle 小节标题
     * @param sorted       按数值降序排序的发送者统计
     * @param limit        展示前多少名
     * @param unames       昵称映射
     * @param faces        头像 URL 映射
     */
    private void drawSenderRankingChart(String sectionTitle, List<Map.Entry<String, Double>> sorted, int limit, Map<String, String> unames, Map<String, String> faces) {
        drawSenderRankingChart(sectionTitle, sorted, limit, unames, faces, null, null);
    }

    /**
     * 绘制发送者排行榜
     *
     * @param sectionTitle  小节标题
     * @param sorted        按数值降序排序的发送者统计
     * @param limit         展示前多少名
     * @param unames        昵称映射
     * @param faces         头像 URL 映射
     * @param barStartColor 条形渐变起始颜色
     * @param barEndColor   条形渐变终止颜色
     */
    private void drawSenderRankingChart(String sectionTitle, List<Map.Entry<String, Double>> sorted, int limit, Map<String, String> unames, Map<String, String> faces, Color barStartColor, Color barEndColor) {
        List<Map.Entry<String, Double>> top = sorted.stream().limit(limit).toList();
        drawSection(sectionTitle + " (Top " + top.size() + ")");

        List<String> faceUrls = new ArrayList<>();
        List<String> topUids = new ArrayList<>();
        for (Map.Entry<String, Double> entry : top) {
            String senderUid = entry.getKey();
            topUids.add(senderUid);
            faceUrls.add(faces.get(senderUid));
        }
        List<Optional<BufferedImage>> faceImages = bilibili.asyncGetBilibiliImages(faceUrls).join();
        BufferedImage defaultFace = loadDefaultFace();

        List<ChartPainter.RankingItem> items = new ArrayList<>();
        for (int i = 0; i < top.size(); i++) {
            items.add(new ChartPainter.RankingItem(faceImages.get(i).orElse(defaultFace), unames.getOrDefault(topUids.get(i), MISSING_UNAME), top.get(i).getValue()));
        }
        ChartPainter.renderRankingChart(items, CHART_WIDTH, font, barStartColor, barEndColor, null, null).ifPresent(this.painter::drawImage);
    }

    /**
     * 获取最近一场直播的时间范围
     *
     * @return 时间范围，不可用时返回 null，单位：毫秒
     */
    private long[] getLiveRange() {
        Optional<Long> optionalStartTime = liveDataService.getLiveStartTime(LivePlatform.BILIBILI.getName(), up.getUid());
        Optional<Long> optionalEndTime = liveDataService.getLiveEndTime(LivePlatform.BILIBILI.getName(), up.getUid());
        if (optionalStartTime.isPresent() && optionalEndTime.isPresent() && optionalEndTime.get() > optionalStartTime.get()) {
            return new long[]{optionalStartTime.get(), optionalEndTime.get()};
        }
        return null;
    }

    /**
     * 绘制直播报告曲线图
     *
     * @param samples    曲线图数据点列表
     * @param cumulative 是否为累计曲线
     */
    private void drawLineChart(List<ChartPainter.LinePoint> samples, boolean cumulative) {
        long[] range = getLiveRange();
        ChartPainter.renderLineChart(samples, cumulative, 20, CHART_WIDTH, font, range != null ? range[0] : null, range != null ? range[1] : null).ifPresent(this.painter::drawImage);
    }

    /**
     * 绘制弹幕分析模块
     */
    private void drawDanmuAnalysis() {
        if (!config.isEnableDanmuAnalysis()) {
            return;
        }

        String platform = LivePlatform.BILIBILI.getName();
        String uid = up.getUid();

        List<JSONObject> danmus = liveDataService.getDanmu(platform, uid, JSONObject.class);
        List<JSONObject> emojis = liveDataService.getEmoji(platform, uid, JSONObject.class);
        List<JSONObject> all = Stream.concat(danmus.stream(), emojis.stream()).toList();
        int count = all.size();

        if (count == 0) {
            return;
        }

        if (config.isShowDanmuDetails()) {
            long senderCount = all.stream().map(json -> json.getString("sender")).distinct().count();
            String tip = count + " 条 / " + senderCount + " 人";
            drawTitle("弹幕分析", tip);
        } else {
            drawTitle("弹幕分析");
        }

        // 按发送者分组统计弹幕数
        Map<String, Long> countBySender = all.stream().collect(Collectors.groupingBy(json -> json.getString("sender"), Collectors.counting()));
        List<Map.Entry<String, Long>> sorted = countBySender.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .toList();

        // 批量获取排行榜和分布图需要展示的用户资料
        Set<String> rankingUids = sorted.stream().limit(Math.max(0, config.getDanmuRankingLimit())).map(Map.Entry::getKey).collect(Collectors.toSet());
        Set<String> shownUids = new HashSet<>(rankingUids);
        if (config.isShowDanmuSenderDistributionChart()) {
            sorted.stream().filter(entry -> (double) entry.getValue() / all.size() > 0.05).map(Map.Entry::getKey).forEach(shownUids::add);
        }
        Pair<Map<String, String>, Map<String, String>> profiles = queryUserProfiles(shownUids, rankingUids);

        // 弹幕排行榜
        if (config.getDanmuRankingLimit() > 0) {
            drawSenderRankingChart("弹幕排行榜", sorted.stream().map(entry -> Map.entry(entry.getKey(), (double) entry.getValue())).toList(), config.getDanmuRankingLimit(), profiles.getLeft(), profiles.getRight());
        }

        if (config.isShowDanmuGrowthChart() || config.isShowDanmuInteractionChart()) {
            List<ChartPainter.LinePoint> samples = all.stream()
                    .map(json -> new ChartPainter.LinePoint(json.getLongValue("timestamp"), 1.0))
                    .toList();

            // 弹幕累计曲线图
            if (config.isShowDanmuGrowthChart()) {
                drawSection("弹幕累计曲线图");
                drawLineChart(samples, true);
            }

            // 弹幕互动曲线图
            if (config.isShowDanmuInteractionChart()) {
                drawSection("弹幕互动曲线图");
                drawLineChart(samples, false);
            }
        }

        // 弹幕类型分布图
        if (config.isShowDanmuTypeDistributionChart()) {
            drawSection("弹幕类型分布图");

            List<ChartPainter.DistributionSlice> slices = new ArrayList<>();
            slices.add(new ChartPainter.DistributionSlice("普通弹幕", danmus.size()));
            slices.add(new ChartPainter.DistributionSlice("表情弹幕", emojis.size()));
            ChartPainter.renderDistributionChart(slices, CHART_WIDTH, font).ifPresent(this.painter::drawImage);
        }

        // 发送弹幕观众分布图
        if (config.isShowDanmuSenderDistributionChart()) {
            List<ChartPainter.DistributionSlice> slices = new ArrayList<>();
            long otherCount = 0;
            for (Map.Entry<String, Long> entry : sorted) {
                if ((double) entry.getValue() / all.size() > 0.05) {
                    slices.add(new ChartPainter.DistributionSlice(profiles.getLeft().getOrDefault(entry.getKey(), MISSING_UNAME), entry.getValue()));
                } else {
                    otherCount += entry.getValue();
                }
            }
            if (otherCount > 0) {
                slices.add(new ChartPainter.DistributionSlice("其他观众", otherCount));
            }

            drawSection("发送弹幕观众分布图");
            ChartPainter.renderDistributionChart(slices, CHART_WIDTH, font).ifPresent(this.painter::drawImage);
        }

        // 弹幕词云
        if (config.isShowDanmuWordCloud()) {
            drawSection("弹幕词云");
            int wordCloudLimit = bilibiliProperties.getLive().getWordCloudLimit();
            if (wordCloudLimit > 0) {
                Map<String, Long> frequency = new HashMap<>();
                boolean debugEnabled = bilibiliProperties.getDebug().isWordCloudDebug();
                StringBuilder debug = new StringBuilder();
                long danmuCount = 0;
                long totalTokens = 0;

                for (JSONObject danmu : danmus) {
                    String contentText = danmu.getString("contentText");
                    if (StringUtils.isBlank(contentText)) {
                        continue;
                    }

                    danmuCount++;
                    List<SegToken> tokens = wordCloudService.segment(contentText);
                    totalTokens += tokens.size();

                    if (debugEnabled) {
                        debug.append("原文：").append(contentText).append("\n");
                        debug.append("切词：").append(tokens.stream().map(token -> token.word).collect(Collectors.joining(" | "))).append("\n");
                    }

                    for (SegToken token : tokens) {
                        if (StringUtils.isNotBlank(token.word)) {
                            frequency.merge(token.word, 1L, Long::sum);
                        }
                    }
                }

                List<WordCloudPainter.WordItem> words = frequency.entrySet().stream()
                        .map(entry -> new WordCloudPainter.WordItem(entry.getKey(), entry.getValue()))
                        .toList();
                WordCloudPainter.renderWordCloud(words, CHART_WIDTH, 500, font, wordCloudLimit).ifPresent(this.painter::drawImage);

                if (debugEnabled) {
                    try {
                        debug.append("统计：弹幕数 ").append(danmuCount)
                                .append("，词条数 ").append(totalTokens)
                                .append("，去重词数 ").append(frequency.size()).append("\n");

                        debug.append("词频排序（降序）：\n");
                        frequency.entrySet().stream()
                                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                                .forEach(entry -> debug.append(entry.getKey())
                                        .append("（").append(entry.getValue()).append("）").append("\n"));

                        Path directory = Paths.get("debug", "WordCloud");
                        Files.createDirectories(directory);
                        DateTimeFormatter fileTimestamp = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
                        Path file = directory.resolve("word-cloud-debug-" + up.getUname() + "-" + fileTimestamp.format(LocalDateTime.now()) + ".log");
                        Files.write(file, debug.toString().getBytes(StandardCharsets.UTF_8));
                        log.info("弹幕词云分词调试结果已输出至：{}", file.toAbsolutePath());
                    } catch (IOException e) {
                        log.error("输出弹幕词云分词调试结果失败", e);
                    }
                }
            }
        }

        this.painter.setPos(MARGIN, this.painter.getY() + 25);
    }

    /**
     * 获取一条盲盒记录包含的盲盒数量
     *
     * @param box 盲盒记录
     * @return 盲盒数量
     */
    private long getBoxCount(JSONObject box) {
        JSONObject randomGiftInfo = box.getJSONObject("randomGiftInfo");
        Integer count = randomGiftInfo != null ? randomGiftInfo.getInteger("count") : null;
        return count != null ? count : 1;
    }

    /**
     * 绘制盲盒分析模块
     */
    private void drawBoxAnalysis() {
        if (!config.isEnableBoxAnalysis()) {
            return;
        }

        String platform = LivePlatform.BILIBILI.getName();
        String uid = up.getUid();

        List<JSONObject> boxes = liveDataService.getRandomGift(platform, uid, JSONObject.class);
        if (CollectionUtils.isEmpty(boxes)) {
            return;
        }

        List<TextWithStyle> tips = new ArrayList<>();
        if (config.isShowBoxDetails()) {
            long totalCount = boxes.stream().mapToLong(this::getBoxCount).sum();
            tips.add(new TextWithStyle(totalCount + " 个", CommonPainter.TEXT_FONT_SIZE, COLOR_DEEP_PURPLE));
            tips.add(new TextWithStyle(" / ", CommonPainter.TEXT_FONT_SIZE, COLOR_DEEP_PURPLE));
            long senderCount = boxes.stream().map(json -> json.getString("sender")).distinct().count();
            tips.add(new TextWithStyle(senderCount + " 人", CommonPainter.TEXT_FONT_SIZE, COLOR_DEEP_PURPLE));
        }
        if (config.isShowBoxProfitDetails()) {
            if (CollectionUtils.isNotEmpty(tips)) {
                tips.add(new TextWithStyle(" / ", CommonPainter.TEXT_FONT_SIZE, COLOR_DEEP_PURPLE));
            }

            BigDecimal totalProfit = boxes.stream().map(json -> json.getBigDecimal("profit")).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (totalProfit.signum() > 0) {
                tips.add(new TextWithStyle("赚了 ", CommonPainter.TEXT_FONT_SIZE, COLOR_DEEP_PURPLE));
                tips.add(new TextWithStyle(totalProfit.abs().stripTrailingZeros().toPlainString(), CommonPainter.TEXT_FONT_SIZE, Color.RED));
                tips.add(new TextWithStyle(" 元", CommonPainter.TEXT_FONT_SIZE, COLOR_DEEP_PURPLE));
            } else if (totalProfit.signum() < 0) {
                tips.add(new TextWithStyle("亏了 ", CommonPainter.TEXT_FONT_SIZE, COLOR_DEEP_PURPLE));
                tips.add(new TextWithStyle(totalProfit.abs().stripTrailingZeros().toPlainString(), CommonPainter.TEXT_FONT_SIZE, Color.GREEN));
                tips.add(new TextWithStyle(" 元", CommonPainter.TEXT_FONT_SIZE, COLOR_DEEP_PURPLE));
            } else {
                tips.add(new TextWithStyle("不赚不亏", CommonPainter.TEXT_FONT_SIZE, COLOR_DEEP_PURPLE));
            }
        }
        if (CollectionUtils.isEmpty(tips)) {
            drawTitle("盲盒分析");
        } else {
            drawTitle("盲盒分析", tips);
        }

        // 按发送者分组统计盲盒数量与盈亏
        Map<String, Long> countBySender = boxes.stream().collect(Collectors.groupingBy(json -> json.getString("sender"), Collectors.summingLong(this::getBoxCount)));
        Map<String, BigDecimal> profitBySender = boxes.stream().collect(Collectors.groupingBy(json -> json.getString("sender"), Collectors.reducing(BigDecimal.ZERO, json -> json.getBigDecimal("profit"), BigDecimal::add)));
        List<Map.Entry<String, Double>> sortedCount = countBySender.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .map(entry -> Map.entry(entry.getKey(), (double) entry.getValue()))
                .toList();
        List<Map.Entry<String, Double>> sortedProfit = profitBySender.entrySet().stream()
                .sorted(Map.Entry.<String, BigDecimal>comparingByValue().reversed())
                .map(entry -> Map.entry(entry.getKey(), entry.getValue().doubleValue()))
                .toList();

        // 批量获取两个排行榜需要展示的用户资料
        Set<String> shownUids = Stream.concat(sortedCount.stream().limit(Math.max(0, config.getBoxRankingLimit())), sortedProfit.stream().limit(Math.max(0, config.getBoxProfitRankingLimit()))).map(Map.Entry::getKey).collect(Collectors.toSet());
        Pair<Map<String, String>, Map<String, String>> profiles = queryUserProfiles(shownUids, shownUids);

        // 盲盒数量排行榜
        if (config.getBoxRankingLimit() > 0) {
            drawSenderRankingChart("盲盒数量排行榜", sortedCount, config.getBoxRankingLimit(), profiles.getLeft(), profiles.getRight());
        }

        // 盲盒盈亏排行榜
        if (config.getBoxProfitRankingLimit() > 0) {
            boolean hasPositive = sortedProfit.stream().anyMatch(entry -> entry.getValue() > 0);
            boolean hasNegative = sortedProfit.stream().anyMatch(entry -> entry.getValue() < 0);
            Color barStartColor = null;
            Color barEndColor = null;
            if (hasPositive && !hasNegative) {
                barStartColor = ChartPainter.COLOR_DEEP_RED;
                barEndColor = ChartPainter.COLOR_LIGHT_RED;
            } else if (hasNegative && !hasPositive) {
                barStartColor = ChartPainter.COLOR_DEEP_GREEN;
                barEndColor = ChartPainter.COLOR_LIGHT_GREEN;
            }
            drawSenderRankingChart("盲盒盈亏排行榜", sortedProfit, config.getBoxProfitRankingLimit(), profiles.getLeft(), profiles.getRight(), barStartColor, barEndColor);
        }

        if (config.isShowBoxGrowthChart() || config.isShowBoxInteractionChart()) {
            List<ChartPainter.LinePoint> countSamples = boxes.stream()
                    .map(json -> new ChartPainter.LinePoint(json.getLongValue("timestamp"), getBoxCount(json)))
                    .toList();

            // 盲盒数量累计曲线图
            if (config.isShowBoxGrowthChart()) {
                drawSection("盲盒数量累计曲线图");
                drawLineChart(countSamples, true);
            }

            // 盲盒数量互动曲线图
            if (config.isShowBoxInteractionChart()) {
                drawSection("盲盒数量互动曲线图");
                drawLineChart(countSamples, false);
            }
        }

        if (config.isShowBoxProfitGrowthChart() || config.isShowBoxProfitInteractionChart()) {
            List<ChartPainter.LinePoint> profitSamples = boxes.stream()
                    .map(json -> new ChartPainter.LinePoint(json.getLongValue("timestamp"), json.getBigDecimal("profit").doubleValue()))
                    .toList();

            // 盲盒盈亏累计曲线图
            if (config.isShowBoxProfitGrowthChart()) {
                drawSection("盲盒盈亏累计曲线图");
                drawLineChart(profitSamples, true);
            }

            // 盲盒盈亏互动曲线图
            if (config.isShowBoxProfitInteractionChart()) {
                drawSection("盲盒盈亏互动曲线图");
                drawLineChart(profitSamples, false);
            }
        }

        // 盲盒盈亏分布图
        if (config.isShowBoxProfitDistributionChart()) {
            long profitCount = 0;
            long evenCount = 0;
            long lossCount = 0;
            for (JSONObject box : boxes) {
                BigDecimal profit = box.getBigDecimal("profit");
                long count = getBoxCount(box);
                if (profit.signum() > 0) {
                    profitCount += count;
                } else if (profit.signum() < 0) {
                    lossCount += count;
                } else {
                    evenCount += count;
                }
            }

            List<ChartPainter.DistributionSlice> slices = new ArrayList<>();
            if (profitCount > 0) {
                slices.add(new ChartPainter.DistributionSlice("赚了", profitCount));
            }
            if (evenCount > 0) {
                slices.add(new ChartPainter.DistributionSlice("不赚不亏", evenCount));
            }
            if (lossCount > 0) {
                slices.add(new ChartPainter.DistributionSlice("亏了", lossCount));
            }

            drawSection("盲盒盈亏分布图");
            ChartPainter.renderDistributionChart(slices, CHART_WIDTH, font).ifPresent(this.painter::drawImage);
        }

        // 盲盒爆出礼物分布图
        if (config.isShowBoxGiftDistributionChart()) {
            Map<String, Long> countByGiftName = boxes.stream().collect(Collectors.groupingBy(json -> json.getJSONObject("giftInfo").getString("name"), Collectors.summingLong(this::getBoxCount)));
            List<Map.Entry<String, Long>> sortedGifts = countByGiftName.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .toList();

            List<ChartPainter.DistributionSlice> slices = sortedGifts.stream()
                    .map(entry -> new ChartPainter.DistributionSlice(entry.getKey(), entry.getValue()))
                    .toList();

            drawSection("盲盒爆出礼物分布图");
            ChartPainter.renderDistributionChart(slices, CHART_WIDTH, font).ifPresent(this.painter::drawImage);
        }

        this.painter.setPos(MARGIN, this.painter.getY() + 25);
    }

    /**
     * 获取一条礼物记录包含的礼物数量
     *
     * @param gift 礼物记录
     * @return 礼物数量
     */
    private long getGiftCount(JSONObject gift) {
        JSONObject giftInfo = gift.getJSONObject("giftInfo");
        Integer count = giftInfo != null ? giftInfo.getInteger("count") : null;
        return count != null ? count : 1;
    }

    /**
     * 绘制礼物分析模块
     */
    private void drawGiftAnalysis() {
        if (!config.isEnableGiftAnalysis()) {
            return;
        }

        String platform = LivePlatform.BILIBILI.getName();
        String uid = up.getUid();

        List<JSONObject> freeGifts = liveDataService.getFreeGift(platform, uid, JSONObject.class);
        List<JSONObject> paidGifts = liveDataService.getPaidGift(platform, uid, JSONObject.class);
        List<JSONObject> boxes = liveDataService.getRandomGift(platform, uid, JSONObject.class);

        if (CollectionUtils.isEmpty(freeGifts) && CollectionUtils.isEmpty(paidGifts) && CollectionUtils.isEmpty(boxes)) {
            return;
        }

        if (config.isShowGiftDetails()) {
            BigDecimal totalValue = Stream.concat(paidGifts.stream(), boxes.stream()).map(json -> json.getBigDecimal("value")).reduce(BigDecimal.ZERO, BigDecimal::add);
            long senderCount = Stream.concat(Stream.concat(paidGifts.stream(), freeGifts.stream()), boxes.stream())
                    .map(json -> json.getString("sender"))
                    .distinct()
                    .count();
            String tip = String.format("%.1f 元 / %d 人", totalValue, senderCount);
            drawTitle("礼物分析", tip);
        } else {
            drawTitle("礼物分析");
        }

        if (CollectionUtils.isEmpty(paidGifts) && CollectionUtils.isEmpty(boxes)) {
            this.painter.setPos(MARGIN, this.painter.getY() + 25);
            return;
        }

        // 按发送者分组统计礼物价值
        List<ChartPainter.LinePoint> valueSamples = new ArrayList<>();
        Map<String, BigDecimal> valueBySender = new HashMap<>();
        for (JSONObject gift : paidGifts) {
            BigDecimal value = gift.getBigDecimal("value");
            valueSamples.add(new ChartPainter.LinePoint(gift.getLongValue("timestamp"), value.doubleValue()));
            valueBySender.merge(gift.getString("sender"), value, BigDecimal::add);
        }
        for (JSONObject box : boxes) {
            BigDecimal value = box.getBigDecimal("value");
            valueSamples.add(new ChartPainter.LinePoint(box.getLongValue("timestamp"), value.doubleValue()));
            valueBySender.merge(box.getString("sender"), value, BigDecimal::add);
        }
        List<Map.Entry<String, Double>> sorted = valueBySender.entrySet().stream()
                .sorted(Map.Entry.<String, BigDecimal>comparingByValue().reversed())
                .map(entry -> Map.entry(entry.getKey(), entry.getValue().doubleValue()))
                .toList();

        // 礼物排行榜
        if (config.getGiftRankingLimit() > 0) {
            Set<String> rankingUids = sorted.stream().limit(config.getGiftRankingLimit()).map(Map.Entry::getKey).collect(Collectors.toSet());
            Pair<Map<String, String>, Map<String, String>> profiles = queryUserProfiles(rankingUids, rankingUids);
            drawSenderRankingChart("礼物排行榜", sorted, config.getGiftRankingLimit(), profiles.getLeft(), profiles.getRight());
        }

        if (config.isShowGiftGrowthChart() || config.isShowGiftInteractionChart()) {
            // 礼物累计曲线图
            if (config.isShowGiftGrowthChart()) {
                drawSection("礼物累计曲线图");
                drawLineChart(valueSamples, true);
            }

            // 礼物互动曲线图
            if (config.isShowGiftInteractionChart()) {
                drawSection("礼物互动曲线图");
                drawLineChart(valueSamples, false);
            }
        }

        // 礼物类型分布图
        if (config.isShowGiftTypeDistributionChart()) {
            Map<String, Long> countByGiftName = paidGifts.stream().collect(Collectors.groupingBy(json -> json.getJSONObject("giftInfo").getString("name"), Collectors.summingLong(this::getGiftCount)));
            for (JSONObject box : boxes) {
                JSONObject randomGiftInfo = box.getJSONObject("randomGiftInfo");
                if (randomGiftInfo != null && StringUtils.isNotBlank(randomGiftInfo.getString("name"))) {
                    countByGiftName.merge(randomGiftInfo.getString("name"), getBoxCount(box), Long::sum);
                }
            }
            List<Map.Entry<String, Long>> sortedGifts = countByGiftName.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .toList();

            List<ChartPainter.DistributionSlice> slices = sortedGifts.stream()
                    .map(entry -> new ChartPainter.DistributionSlice(entry.getKey(), entry.getValue()))
                    .toList();

            drawSection("礼物类型分布图");
            ChartPainter.renderDistributionChart(slices, CHART_WIDTH, font).ifPresent(this.painter::drawImage);
        }

        this.painter.setPos(MARGIN, this.painter.getY() + 25);
    }

    /**
     * 绘制 SC（醒目留言）分析模块
     */
    private void drawSuperChatAnalysis() {
        if (!config.isEnableSuperChatAnalysis()) {
            return;
        }

        String platform = LivePlatform.BILIBILI.getName();
        String uid = up.getUid();

        List<JSONObject> superChats = liveDataService.getSuperChat(platform, uid, JSONObject.class);
        if (CollectionUtils.isEmpty(superChats)) {
            return;
        }

        if (config.isShowSuperChatDetails()) {
            BigDecimal totalValue = superChats.stream().map(json -> json.getBigDecimal("value")).reduce(BigDecimal.ZERO, BigDecimal::add);
            long senderCount = superChats.stream().map(json -> json.getString("sender")).distinct().count();
            String tip = totalValue.stripTrailingZeros().toPlainString() + " 元 / " + senderCount + " 人";
            drawTitle("SC（醒目留言）分析", tip);
        } else {
            drawTitle("SC（醒目留言）分析");
        }

        // 按发送者分组统计 SC（醒目留言）金额
        Map<String, BigDecimal> valueBySender = superChats.stream().collect(Collectors.groupingBy(json -> json.getString("sender"), Collectors.reducing(BigDecimal.ZERO, json -> json.getBigDecimal("value"), BigDecimal::add)));
        List<Map.Entry<String, Double>> sorted = valueBySender.entrySet().stream()
                .sorted(Map.Entry.<String, BigDecimal>comparingByValue().reversed())
                .map(entry -> Map.entry(entry.getKey(), entry.getValue().doubleValue()))
                .toList();

        // SC（醒目留言）排行榜
        if (config.getSuperChatRankingLimit() > 0) {
            Set<String> rankingUids = sorted.stream().limit(config.getSuperChatRankingLimit()).map(Map.Entry::getKey).collect(Collectors.toSet());
            Pair<Map<String, String>, Map<String, String>> profiles = queryUserProfiles(rankingUids, rankingUids);
            drawSenderRankingChart("SC（醒目留言）排行榜", sorted, config.getSuperChatRankingLimit(), profiles.getLeft(), profiles.getRight());
        }

        if (config.isShowSuperChatGrowthChart() || config.isShowSuperChatInteractionChart()) {
            List<ChartPainter.LinePoint> samples = superChats.stream()
                    .map(json -> new ChartPainter.LinePoint(json.getLongValue("timestamp"), json.getBigDecimal("value").doubleValue()))
                    .toList();

            // SC（醒目留言）累计曲线图
            if (config.isShowSuperChatGrowthChart()) {
                drawSection("SC（醒目留言）累计曲线图");
                drawLineChart(samples, true);
            }

            // SC（醒目留言）互动曲线图
            if (config.isShowSuperChatInteractionChart()) {
                drawSection("SC（醒目留言）互动曲线图");
                drawLineChart(samples, false);
            }
        }

        this.painter.setPos(MARGIN, this.painter.getY() + 25);
    }

    /**
     * 绘制大航海分析模块
     */
    private void drawGuardAnalysis() {
        if (!config.isEnableGuardAnalysis()) {
            return;
        }

        String platform = LivePlatform.BILIBILI.getName();
        String uid = up.getUid();

        List<JSONObject> guards = liveDataService.getMemberShip(platform, uid, JSONObject.class);
        if (CollectionUtils.isEmpty(guards)) {
            return;
        }

        // 按大航海类型分组
        Map<GuardType, List<JSONObject>> grouped = guards.stream()
                .filter(json -> StringUtils.isNotBlank(json.getString("type")))
                .collect(Collectors.groupingBy(json -> GuardType.valueOf(json.getString("type"))));

        // 各类型开通月数合计
        long captainMonths = grouped.getOrDefault(GuardType.Captain, List.of()).stream().mapToLong(json -> json.getLongValue("count")).sum();
        long commanderMonths = grouped.getOrDefault(GuardType.Commander, List.of()).stream().mapToLong(json -> json.getLongValue("count")).sum();
        long governorMonths = grouped.getOrDefault(GuardType.Governor, List.of()).stream().mapToLong(json -> json.getLongValue("count")).sum();

        if (config.isShowGuardDetails()) {
            long captainUsers = grouped.getOrDefault(GuardType.Captain, List.of()).stream().map(json -> json.getString("sender")).filter(StringUtils::isNotBlank).distinct().count();
            long commanderUsers = grouped.getOrDefault(GuardType.Commander, List.of()).stream().map(json -> json.getString("sender")).filter(StringUtils::isNotBlank).distinct().count();
            long governorUsers = grouped.getOrDefault(GuardType.Governor, List.of()).stream().map(json -> json.getString("sender")).filter(StringUtils::isNotBlank).distinct().count();
            int detailFontSize = CommonPainter.TIP_FONT_SIZE;
            int valueFontSize = 18;
            int labelValueGap = 6;
            String[] labels = {"舰长 ×", "提督 ×", "总督 ×"};
            long[] months = {captainMonths, commanderMonths, governorMonths};
            long[] users = {captainUsers, commanderUsers, governorUsers};
            Color[] colors = {COLOR_GUARD_CAPTAIN, COLOR_GUARD_COMMANDER, COLOR_GUARD_GOVERNOR};
            String separator = " / ";
            Pair<Integer, Integer> separatorSize = this.painter.getStringWidthAndHeight(separator, detailFontSize);
            int[] labelWidths = new int[labels.length];
            int[] labelHeights = new int[labels.length];
            int[] monthWidths = new int[labels.length];
            int[] monthHeights = new int[labels.length];
            int[] userWidths = new int[labels.length];
            int[] userHeights = new int[labels.length];
            int[] valueWidths = new int[labels.length];
            int[] groupWidths = new int[labels.length];
            int detailWidth = separatorSize.getLeft() * (labels.length - 1);
            int detailHeight = 0;
            for (int i = 0; i < labels.length; i++) {
                Pair<Integer, Integer> labelSize = this.painter.getStringWidthAndHeight(labels[i], detailFontSize);
                Pair<Integer, Integer> monthSize = this.painter.getStringWidthAndHeight(months[i] + " 月", valueFontSize);
                Pair<Integer, Integer> userSize = this.painter.getStringWidthAndHeight(users[i] + " 人", valueFontSize);
                labelWidths[i] = labelSize.getLeft();
                labelHeights[i] = labelSize.getRight();
                monthWidths[i] = monthSize.getLeft();
                monthHeights[i] = monthSize.getRight();
                userWidths[i] = userSize.getLeft();
                userHeights[i] = userSize.getRight();
                valueWidths[i] = Math.max(monthWidths[i], userWidths[i]);
                groupWidths[i] = labelWidths[i] + labelValueGap + valueWidths[i];
                detailWidth += groupWidths[i];
                detailHeight = Math.max(detailHeight, Math.max(labelHeights[i], monthHeights[i] + userHeights[i]));
            }

            int titleY = this.painter.getY();
            int titleHeight = this.painter.getStringWidthAndHeight("大航海分析", CommonPainter.CHAPTER_FONT_SIZE).getRight() + 16;
            drawTitle("大航海分析");
            int detailX = this.painter.getWidth() - MARGIN * 2 - detailWidth;
            int detailY = titleY + (titleHeight - detailHeight) / 2;
            for (int i = 0; i < labels.length; i++) {
                int labelY = detailY + (detailHeight - labelHeights[i]) / 2;
                this.painter.drawTextWithStyle(List.of(new TextWithStyle(labels[i], detailFontSize, colors[i])), new Point(detailX, labelY));

                int valueX = detailX + labelWidths[i] + labelValueGap;
                int valueY = detailY + (detailHeight - monthHeights[i] - userHeights[i]) / 2;
                this.painter.drawTextWithStyle(List.of(new TextWithStyle(months[i] + " 月", valueFontSize, colors[i])), new Point(valueX + (valueWidths[i] - monthWidths[i]) / 2, valueY));
                this.painter.drawTextWithStyle(List.of(new TextWithStyle(users[i] + " 人", valueFontSize, colors[i])), new Point(valueX + (valueWidths[i] - userWidths[i]) / 2, valueY + monthHeights[i]));

                detailX += groupWidths[i];
                if (i < labels.length - 1) {
                    int separatorY = detailY + (detailHeight - separatorSize.getRight()) / 2;
                    this.painter.drawTextWithStyle(List.of(new TextWithStyle(separator, detailFontSize, COLOR_DEEP_PURPLE)), new Point(detailX, separatorY));
                    detailX += separatorSize.getLeft();
                }
            }
        } else {
            drawTitle("大航海分析");
        }

        // 大航海观众列表
        if (config.isShowGuardList()) {
            drawSection("本场开通大航海观众");

            int faceSize = 100;
            int iconSize = 150;
            int textSize = 20;
            int badgeTextSize = 16;
            int badgeHorizontalPadding = 8;
            int badgeVerticalPadding = 4;
            int badgeGap = 6;
            int lineCount = 3;

            // 各类型图标
            Map<GuardType, BufferedImage> icons = new HashMap<>();
            for (GuardType type : List.of(GuardType.Governor, GuardType.Commander, GuardType.Captain)) {
                String resource = switch (type) {
                    case Governor -> "classpath:images/live/governor.png";
                    case Commander -> "classpath:images/live/commander.png";
                    case Captain -> "classpath:images/live/captain.png";
                    default -> null;
                };
                if (StringUtils.isNotBlank(resource)) {
                    try {
                        icons.put(type, ImageIO.read(resourceLoader.getResource(resource).getInputStream()));
                    } catch (IOException e) {
                        log.error("加载 {} 大航海图标失败", type.getName(), e);
                    }
                }
            }

            for (GuardType type : List.of(GuardType.Governor, GuardType.Commander, GuardType.Captain)) {
                List<JSONObject> records = grouped.get(type);
                if (CollectionUtils.isEmpty(records)) {
                    continue;
                }

                Map<Pair<String, String>, Long> monthsBySenderAndOperateType = records.stream()
                        .collect(Collectors.groupingBy(json -> Pair.of(json.getString("sender"), json.getString("operateType")),
                                LinkedHashMap::new, Collectors.summingLong(json -> json.getLongValue("count"))));
                List<JSONObject> list = monthsBySenderAndOperateType.entrySet().stream().map(entry -> {
                    JSONObject guard = new JSONObject();
                    guard.put("sender", entry.getKey().getLeft());
                    guard.put("operateType", entry.getKey().getRight());
                    guard.put("count", entry.getValue());
                    return guard;
                }).toList();

                Color color = switch (type) {
                    case Governor -> COLOR_GUARD_GOVERNOR;
                    case Commander -> COLOR_GUARD_COMMANDER;
                    case Captain -> COLOR_GUARD_CAPTAIN;
                    default -> Color.BLACK;
                };

                Set<String> shownUids = list.stream().map(json -> json.getString("sender")).collect(Collectors.toSet());
                Pair<Map<String, String>, Map<String, String>> profiles = queryUserProfiles(shownUids, shownUids);
                Map<String, String> unames = profiles.getLeft();
                Map<String, String> faceUrls = profiles.getRight();
                List<Optional<BufferedImage>> faces = bilibili.asyncGetBilibiliImages(list.stream().map(json -> faceUrls.get(json.getString("sender"))).toList()).join();
                Map<String, Optional<BufferedImage>> facesByUid = new HashMap<>();
                for (int i = 0; i < list.size(); i++) {
                    facesByUid.put(list.get(i).getString("sender"), faces.get(i));
                }
                BufferedImage icon = icons.get(type);

                for (List<JSONObject> line : ListUtils.partition(list, lineCount)) {
                    int margin = (CHART_WIDTH - iconSize * line.size()) / (line.size() + 1);
                    int y = this.painter.getY();
                    for (int j = 0; j < line.size(); j++) {
                        JSONObject guard = line.get(j);
                        int x = MARGIN + margin + j * (iconSize + margin);
                        Optional<BufferedImage> face = facesByUid.get(guard.getString("sender"));
                        if (face != null && face.isPresent()) {
                            int padding = (iconSize - faceSize) / 2;
                            this.painter.drawImage(ImageUtil.maskToCircle(ImageUtil.resize(face.get(), faceSize, faceSize)), new Point(x + padding, y + padding));
                        }
                        if (icon != null) {
                            this.painter.drawImage(ImageUtil.resize(icon, iconSize, iconSize), new Point(x, y));
                        }
                        String uname = StringUtil.getOmitString(unames.getOrDefault(guard.getString("sender"), MISSING_UNAME), 8);
                        String countText = guard.getLongValue("count") + " 月";
                        String operateType = guard.getString("operateType");
                        String badgeText;
                        Color badgeColor;
                        if (GuardOperateType.ACTIVATION.name().equals(operateType)) {
                            badgeText = GuardOperateType.ACTIVATION.getName();
                            badgeColor = COLOR_GUARD_ACTIVATION;
                        } else if (GuardOperateType.RENEWAL.name().equals(operateType)) {
                            badgeText = GuardOperateType.RENEWAL.getName();
                            badgeColor = COLOR_GUARD_RENEWAL;
                        } else {
                            badgeText = GuardOperateType.UNKNOWN.getName();
                            badgeColor = Color.GRAY;
                        }
                        Pair<Integer, Integer> unameSize = this.painter.getStringWidthAndHeight(uname, textSize);
                        Pair<Integer, Integer> countSize = this.painter.getStringWidthAndHeight(countText, textSize);
                        Pair<Integer, Integer> badgeTextBounds = this.painter.getStringWidthAndHeight(badgeText, badgeTextSize);
                        int badgeWidth = badgeTextBounds.getLeft() + badgeHorizontalPadding * 2;
                        int badgeHeight = badgeTextBounds.getRight() + badgeVerticalPadding * 2;
                        int infoWidth = badgeWidth + badgeGap + countSize.getLeft();
                        int textY = y + iconSize + 10;
                        this.painter.drawTextWithStyle(List.of(new TextWithStyle(uname, textSize, color)), new Point(x + (iconSize - unameSize.getLeft()) / 2, textY));
                        int infoX = x + (iconSize - infoWidth) / 2;
                        int infoY = textY + unameSize.getRight() + 10;
                        this.painter.drawRoundedRectangle(infoX, infoY, badgeWidth, badgeHeight, badgeHeight, badgeColor);
                        this.painter.drawTextWithStyle(List.of(new TextWithStyle(badgeText, badgeTextSize, Color.WHITE)), new Point(infoX + badgeHorizontalPadding, infoY + badgeVerticalPadding));
                        this.painter.drawTextWithStyle(List.of(new TextWithStyle(countText, textSize, Color.BLACK)), new Point(infoX + badgeWidth + badgeGap, infoY + (badgeHeight - countSize.getRight()) / 2));
                    }
                    this.painter.setPos(MARGIN, y + iconSize + textSize * 2 + 44 + this.painter.getRowSpace());
                }
            }
        }

        // 大航海开通类型分布图（按月统计）
        if (config.isShowGuardOperateTypeMonthDistributionChart()) {
            long activationMonths = guards.stream()
                    .filter(json -> GuardOperateType.ACTIVATION.name().equals(json.getString("operateType")))
                    .mapToLong(json -> json.getLongValue("count"))
                    .sum();
            long renewalMonths = guards.stream()
                    .filter(json -> GuardOperateType.RENEWAL.name().equals(json.getString("operateType")))
                    .mapToLong(json -> json.getLongValue("count"))
                    .sum();

            List<ChartPainter.DistributionSlice> slices = new ArrayList<>();
            if (activationMonths > 0) {
                slices.add(new ChartPainter.DistributionSlice(GuardOperateType.ACTIVATION.getName(), activationMonths));
            }
            if (renewalMonths > 0) {
                slices.add(new ChartPainter.DistributionSlice(GuardOperateType.RENEWAL.getName(), renewalMonths));
            }

            drawSection("开通类型分布图 (按月统计)");
            ChartPainter.renderDistributionChart(slices, CHART_WIDTH, font).ifPresent(this.painter::drawImage);
        }

        // 大航海开通类型分布图（按人数统计）
        if (config.isShowGuardOperateTypeUserDistributionChart()) {
            long activationUsers = guards.stream()
                    .filter(json -> GuardOperateType.ACTIVATION.name().equals(json.getString("operateType")))
                    .map(json -> json.getString("sender"))
                    .distinct()
                    .count();
            long renewalUsers = guards.stream()
                    .filter(json -> GuardOperateType.RENEWAL.name().equals(json.getString("operateType")))
                    .map(json -> json.getString("sender"))
                    .distinct()
                    .count();

            List<ChartPainter.DistributionSlice> slices = new ArrayList<>();
            if (activationUsers > 0) {
                slices.add(new ChartPainter.DistributionSlice(GuardOperateType.ACTIVATION.getName(), activationUsers));
            }
            if (renewalUsers > 0) {
                slices.add(new ChartPainter.DistributionSlice(GuardOperateType.RENEWAL.getName(), renewalUsers));
            }

            drawSection("开通类型分布图 (按人数统计)");
            ChartPainter.renderDistributionChart(slices, CHART_WIDTH, font).ifPresent(this.painter::drawImage);
        }

        this.painter.setPos(MARGIN, this.painter.getY() + 25);
    }

    /**
     * 绘制进房分析模块
     */
    private void drawEnterRoomAnalysis() {
        if (!config.isEnableEnterRoomAnalysis()) {
            return;
        }

        String platform = LivePlatform.BILIBILI.getName();
        String uid = up.getUid();

        List<JSONObject> enters = liveDataService.getEnterRoom(platform, uid, JSONObject.class);
        if (CollectionUtils.isEmpty(enters)) {
            return;
        }

        if (config.isShowEnterRoomDetails()) {
            long senderCount = enters.stream().map(json -> json.getString("sender")).distinct().count();
            String tip = enters.size() + " 次 / " + senderCount + " 人";
            drawTitle("进房分析", tip);
        } else {
            drawTitle("进房分析");
        }

        if (config.isShowEnterRoomGrowthChart() || config.isShowEnterRoomInteractionChart()) {
            List<ChartPainter.LinePoint> samples = enters.stream()
                    .map(json -> new ChartPainter.LinePoint(json.getLongValue("timestamp"), 1))
                    .toList();

            // 进房累计曲线图
            if (config.isShowEnterRoomGrowthChart()) {
                drawSection("进房累计曲线图");
                drawLineChart(samples, true);
            }

            // 进房互动曲线图
            if (config.isShowEnterRoomInteractionChart()) {
                drawSection("进房互动曲线图");
                drawLineChart(samples, false);
            }
        }

        this.painter.setPos(MARGIN, this.painter.getY() + 25);
    }

    /**
     * 绘制底部版权信息
     */
    private void drawBottom() {
        this.painter.movePos(0, this.painter.getRowSpace());

        Package currentPackage = getClass().getPackage();
        int copyrightSize = coreProperties.getPaint().getDefaultCopyrightSize();
        TextWithStyle text = new TextWithStyle("Designed by starbot-bilibili-plugin v" + currentPackage.getImplementationVersion(), copyrightSize, COLOR_PINK);

        this.painter.drawCopyright(List.of(List.of(text)), List.of(), MARGIN);
    }

    /**
     * 绘制背景
     */
    private void drawBackground() {
        this.painter.createSolidRoundedRectangleBackground(Color.WHITE, 35);
    }

    /**
     * 查询直播报告所需的昵称和头像
     * @param unameUids 需要昵称的用户 UID 集合
     * @param faceUids 需要头像的用户 UID 集合
     * @return 用户昵称映射和用户头像 URL 映射
     */
    private Pair<Map<String, String>, Map<String, String>> queryUserProfiles(Set<String> unameUids, Set<String> faceUids) {
        try {
            return Pair.of(profileCache.getUnames(unameUids), profileCache.getFaces(faceUids));
        } catch (Exception e) {
            log.error("获取直播报告用户资料失败", e);
            return Pair.of(Collections.emptyMap(), Collections.emptyMap());
        }
    }
}
