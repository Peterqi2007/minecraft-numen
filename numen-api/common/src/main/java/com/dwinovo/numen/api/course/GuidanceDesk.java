package com.dwinovo.numen.api.course;

import java.util.ArrayList;
import java.util.List;

/**
 * 自主模式 owner guidance 的独立旁路队列。它不走通用收件箱：不唤醒空闲、不解停牌、不打断在飞工具。
 * 容量初值 4 条、单条 1000 字、合并注入 3000 字，可配置；超限拒绝并给出原因，不静默截断。
 */
public final class GuidanceDesk {

    public static final int DEFAULT_MAX_PENDING = 4;
    public static final int DEFAULT_MAX_ITEM_CHARS = 1000;
    public static final int DEFAULT_MAX_MERGED_CHARS = 3000;

    public enum Status { QUEUED, DELIVERED, WAITING_RECOVERY, DISCARDED }

    public static final class Item {
        public final long id;
        public final String text;
        public final long createdAt;
        public Status status;

        Item(long id, String text, long createdAt, Status status) {
            this.id = id;
            this.text = text;
            this.createdAt = createdAt;
            this.status = status;
        }
    }

    public record Offer(boolean accepted, String reason, long id) {}

    private final int maxPending;
    private final int maxItemChars;
    private final int maxMergedChars;
    private final List<Item> items = new ArrayList<>();
    private long nextId = 1;
    /** 正在随某次模型请求发送、尚未确认结果的条目。 */
    private final List<Item> inFlight = new ArrayList<>();
    private boolean closing;
    private boolean suspended;

    public GuidanceDesk() {
        this(DEFAULT_MAX_PENDING, DEFAULT_MAX_ITEM_CHARS, DEFAULT_MAX_MERGED_CHARS);
    }

    public GuidanceDesk(int maxPending, int maxItemChars, int maxMergedChars) {
        this.maxPending = Math.max(1, maxPending);
        this.maxItemChars = Math.max(1, maxItemChars);
        this.maxMergedChars = Math.max(1, maxMergedChars);
    }

    /** 当前课程在收尾：拒收新 guidance，直到下一单元重置。 */
    public synchronized void beginClosing() {
        closing = true;
        // 收尾态原子清空当前单元已收到但尚未写入发往模型请求的 guidance；已经进入请求的保留。
        for (Item item : items) {
            item.status = Status.DISCARDED;
        }
        items.clear();
        inFlight.clear();
    }

    /** 新课程单元开始或退出自主模式：重置收尾与暂停标记。 */
    public synchronized void reopen() {
        closing = false;
        suspended = false;
    }

    public synchronized boolean closing() {
        return closing;
    }

    /** 进入 pause / OWNER_STOP 等等待恢复的状态：保留条目但恢复前不投递。 */
    public synchronized void suspend() {
        suspended = true;
        for (Item item : items) {
            item.status = Status.WAITING_RECOVERY;
        }
    }

    public synchronized void resume() {
        suspended = false;
        for (Item item : items) {
            if (item.status == Status.WAITING_RECOVERY) {
                item.status = Status.QUEUED;
            }
        }
    }

    public synchronized boolean suspended() {
        return suspended;
    }

    /** 丢弃全部未投递 guidance（其它 Halted / Failed / ResearchFailed / 退出自主 / 切换单元）。 */
    public synchronized void discardAll() {
        for (Item item : items) {
            item.status = Status.DISCARDED;
        }
        items.clear();
        inFlight.clear();
    }

    /** 只有主人面板输入可以调用这里；角色校验由调用方（及语言桥）负责。 */
    public synchronized Offer offer(String text, long now) {
        if (closing) {
            return new Offer(false, "the current course is closing; the guidance was not accepted", -1);
        }
        if (text == null || text.isBlank()) {
            return new Offer(false, "guidance text is empty", -1);
        }
        String t = text.strip();
        if (t.length() > maxItemChars) {
            return new Offer(false, "guidance is too long (" + t.length() + " chars; limit " + maxItemChars + ")", -1);
        }
        int pending = 0;
        for (Item item : items) {
            if (item.status == Status.QUEUED || item.status == Status.WAITING_RECOVERY) {
                pending++;
            }
        }
        if (pending >= maxPending) {
            return new Offer(false, "too many pending guidance entries (limit " + maxPending + ")", -1);
        }
        if (mergedLength() + t.length() + 1 > maxMergedChars) {
            return new Offer(false, "guidance would exceed the merged limit of " + maxMergedChars + " chars", -1);
        }
        Item item = new Item(nextId++, t, now, suspended ? Status.WAITING_RECOVERY : Status.QUEUED);
        items.add(item);
        return new Offer(true, "", item.id);
    }

    /** 只在有 run、非收尾、未暂停且 ACTIVE 时由模型边界调用；返回合并后的一批文本，空串表示没有。 */
    public synchronized String takeForModel() {
        if (closing || suspended) {
            return "";
        }
        List<Item> ready = new ArrayList<>();
        int length = 0;
        for (Item item : items) {
            if (item.status != Status.QUEUED) {
                continue;
            }
            if (length + item.text.length() + (ready.isEmpty() ? 0 : 1) > maxMergedChars) {
                break;
            }
            ready.add(item);
            length += item.text.length() + (ready.size() > 1 ? 1 : 0);
        }
        if (ready.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("<guidance>\n");
        for (int i = 0; i < ready.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(ready.get(i).text);
        }
        sb.append("\n</guidance>");
        inFlight.clear();
        inFlight.addAll(ready);
        return sb.toString();
    }

    /** 这批 guidance 已经实际随模型请求发出；此时才从待投递里移出并标记已送达。 */
    public synchronized void delivered(String text) {
        for (Item item : inFlight) {
            item.status = Status.DELIVERED;
            items.remove(item);
        }
        inFlight.clear();
    }

    /** 主人可在 UI 查看并取消自己的未投递 guidance；已送达的不可取消。 */
    public synchronized boolean cancel(long id) {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).id == id) {
                items.get(i).status = Status.DISCARDED;
                items.remove(i);
                return true;
            }
        }
        return false;
    }

    public synchronized List<Item> items() {
        return List.copyOf(items);
    }

    private int mergedLength() {
        int total = 0;
        for (Item item : items) {
            if (item.status == Status.QUEUED || item.status == Status.WAITING_RECOVERY) {
                total += item.text.length() + (total == 0 ? 0 : 1);
            }
        }
        return total;
    }
}
