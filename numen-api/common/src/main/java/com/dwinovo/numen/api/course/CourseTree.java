package com.dwinovo.numen.api.course;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 服务器 advancement 注册表的纯树快照（不依赖 Minecraft 类，便于单测）。
 *
 * <p>每个节点保留真实父链（包括没有 display 的技术型中间节点），节点是否可见与分值由服务端从 display 读取。
 * 主题由根 advancement 的 id 标识；所有遍历都限制在该根节点的子树内。
 */
public final class CourseTree {

    /** 一个 advancement 节点；可见节点才有分数（task=1、goal=3、challenge=10，由服务端映射）。 */
    public record Node(String id, String parentId, int score, boolean visible) {
        public Node {
            id = id == null ? "" : id;
            parentId = parentId == null ? "" : parentId;
            score = visible ? Math.max(0, score) : 0;
        }
    }

    public record Descendant(String id, int level) {}

    private final Map<String, Node> nodes;
    private final Map<String, List<String>> children;

    public CourseTree(Collection<Node> input) {
        Map<String, Node> map = new LinkedHashMap<>();
        if (input != null) {
            for (Node n : input) {
                if (n != null && !n.id().isBlank()) {
                    map.putIfAbsent(n.id(), n);
                }
            }
        }
        this.nodes = Collections.unmodifiableMap(map);
        Map<String, List<String>> kids = new HashMap<>();
        for (Node n : map.values()) {
            if (!n.parentId().isBlank() && map.containsKey(n.parentId())) {
                kids.computeIfAbsent(n.parentId(), k -> new ArrayList<>()).add(n.id());
            }
        }
        for (List<String> list : kids.values()) {
            list.sort(String::compareTo);
        }
        this.children = kids;
    }

    public static CourseTree empty() {
        return new CourseTree(List.of());
    }

    public Node node(String id) {
        return id == null ? null : nodes.get(id);
    }

    public Collection<Node> nodes() {
        return nodes.values();
    }

    public List<String> children(String id) {
        return children.getOrDefault(id, List.of());
    }

    /** 根 advancement：父节点为空，或父节点不在当前注册表里；必须是可见节点。 */
    public boolean isAchievementRoot(String id) {
        Node n = node(id);
        return n != null && n.visible() && (n.parentId().isBlank() || !nodes.containsKey(n.parentId()));
    }

    /** 沿 parent 链回溯的全部祖先（不含自己），从近到远。遇到断链、自环或重复即停。 */
    public List<String> ancestors(String id) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        Node n = node(id);
        while (n != null && !n.parentId().isBlank() && seen.add(n.id())) {
            String parent = n.parentId();
            if (!nodes.containsKey(parent)) {
                break;
            }
            out.add(parent);
            n = nodes.get(parent);
        }
        return out;
    }

    /** 主题根子树里的可见节点，按子节点 id 字典序深度优先前序排列。 */
    public List<String> visibleInTheme(String themeId) {
        List<String> out = new ArrayList<>();
        Node root = node(themeId);
        if (root == null) {
            return out;
        }
        Deque<String> stack = new ArrayDeque<>();
        Set<String> seen = new LinkedHashSet<>();
        stack.push(root.id());
        while (!stack.isEmpty()) {
            String id = stack.pop();
            if (!seen.add(id)) {
                continue;
            }
            Node n = nodes.get(id);
            if (n == null) {
                continue;
            }
            if (n.visible()) {
                out.add(id);
            }
            List<String> kids = children(id);
            for (int i = kids.size() - 1; i >= 0; i--) {
                stack.push(kids.get(i));
            }
        }
        return out;
    }

    public int scoreOf(String id) {
        Node n = node(id);
        return n == null || !n.visible() ? 0 : n.score();
    }

    /** 主题下未完成的可见成就总分。 */
    public int remainingScore(String themeId, Predicate<String> done) {
        int total = 0;
        for (String id : visibleInTheme(themeId)) {
            if (!done.test(id)) {
                total += scoreOf(id);
            }
        }
        return total;
    }

    /** 可见节点在主题子树内的深度（根为 0）；不在主题内返回 -1。 */
    public int depthInTheme(String themeId, String id) {
        if (id == null || id.isBlank() || node(id) == null) {
            return -1;
        }
        if (id.equals(themeId)) {
            return 0;
        }
        Node n = node(id);
        int depth = 0;
        Set<String> seen = new LinkedHashSet<>();
        while (n != null && !n.parentId().isBlank() && seen.add(n.id())) {
            depth++;
            if (n.parentId().equals(themeId)) {
                return depth;
            }
            n = node(n.parentId());
        }
        return -1;
    }

    /** anchor 的可见后代（不含 anchor 自己），附带从 anchor 起的边距离；经过不可见节点也计入层数。 */
    public List<Descendant> visibleDescendants(String themeId, String anchorId) {
        List<Descendant> out = new ArrayList<>();
        if (node(themeId) == null || node(anchorId) == null || depthInTheme(themeId, anchorId) < 0) {
            return out;
        }
        Deque<Descendant> queue = new ArrayDeque<>();
        Set<String> seen = new LinkedHashSet<>();
        queue.add(new Descendant(anchorId, 0));
        seen.add(anchorId);
        while (!queue.isEmpty()) {
            Descendant d = queue.removeFirst();
            if (d.level() > 0) {
                Node n = node(d.id());
                if (n != null && n.visible()) {
                    out.add(d);
                }
            }
            for (String kid : children(d.id())) {
                if (seen.add(kid)) {
                    queue.addLast(new Descendant(kid, d.level() + 1));
                }
            }
        }
        return out;
    }
}
