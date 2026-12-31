package cn.iocoder.yudao.module.crm.service.customer;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.crm.dal.dataobject.nature.CrmCustomerNatureDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * 「客户标签 / 客户性质」历史脏数据启动修复的纯逻辑（不依赖 Spring、DB，可直接单测）。
 *
 * <p>背景：旧入口允许把多个标签粘贴进同一个标签名（如「AM9-自用，无WA」），历史数据里因此存在
 * 名称包含逗号/顿号/分号/换行的「组合标签」，以及（可能存在的）同父级重名标签、同租户重名性质、
 * 客户/线索上指向已删除标签的悬挂 id。修复只做可从数据本身证明正确的变换：</p>
 * <ul>
 *     <li>组合标签按中英文逗号、顿号、中英文分号、换行（Excel 单元格内 Alt+Enter）拆成单个标签；
 *     已有同名标签（trim、忽略大小写、优先一级）
 *     直接复用，找不到才新建一级标签；</li>
 *     <li>同一父级下重名标签（trim、忽略大小写）保留最小 id，其余 id 映射到保留 id 后软删除；</li>
 *     <li>同一租户下重名性质（trim、忽略大小写）保留最小 id，其余 id 映射到保留 id 后软删除；
 *     名称自身包含分隔符的性质只提示、不拆分不删除不合并；</li>
 *     <li>客户 / 线索的 tag_ids 先按映射替换，再过滤掉不存在或已软删除的标签 id，最后去重保序。</li>
 * </ul>
 *
 * <p>标签与性质是两张互相独立的表，本类从不按名称跨表比较，因此「标签与性质同名」的数据不会被改动。</p>
 */
public final class CrmTagLegacyRepairSupport {

    /**
     * 与 CrmCustomerServiceImpl 中 DEFAULT_PALETTE 保持一致的 8 色调色板（该常量在 Service 中为 private，
     * 这里镜像一份；调整调色板时两边需同步）。
     */
    public static final String[] DEFAULT_PALETTE = {
            "#0071E3", "#34C759", "#FF9500", "#AF52DE", "#5856D6", "#0D9488", "#FF2D55", "#FF3B30"
    };

    /** 单个标签名称最大长度（与导入逻辑 IMPORT_TAG_NAME_MAX_LENGTH 一致） */
    public static final int MAX_TAG_NAME_LENGTH = 100;

    /** 一个组合标签最多拆分出的标签数量（与导入逻辑 IMPORT_MAX_TAGS_PER_CUSTOMER 一致） */
    public static final int MAX_SPLIT_TAGS = 50;

    /**
     * 旧入口粘贴多标签时可能出现的分隔符：英文逗号、中文逗号、顿号、英文分号、中文分号，
     * 以及换行符（Excel 单元格内 Alt+Enter 产生的 \r / \n；导入侧解析同样把换行视为多标签分隔符）。
     * 连续分隔符视为一个，空段直接丢弃。
     */
    private static final Pattern SEPARATOR_RUN = Pattern.compile("[,，、;；\\r\\n]+");

    /** 与 {@link #SEPARATOR_RUN} 相同的分隔符集合，用于判断名称是否包含分隔符 */
    private static final Pattern SEPARATOR_CHAR = Pattern.compile("[,，、;；\\r\\n]");

    private CrmTagLegacyRepairSupport() {
    }

    // ========== 名称判定 / 拆分 / 归一化 ==========

    /**
     * 标签名是否包含多值分隔符（即旧入口粘贴多标签产生的「组合标签」）。
     * 注意：斜杠「/」不是分隔符（如性质名称「分销商/批发商」视为名称本身）。
     */
    public static boolean isCompoundTagName(String name) {
        return name != null && SEPARATOR_CHAR.matcher(name).find();
    }

    /**
     * 拆分历史组合标签名。
     * <ul>
     *     <li>分隔符：英文逗号、中文逗号、顿号、英文分号、中文分号、换行 \r / \n（连续分隔符视为一个）；</li>
     *     <li>每段去不可见零宽字符并 trim，丢弃空段；</li>
     *     <li>单名超过 100 字符截断到 100 字符（截断后再 trim，并据此去重，避免截断后出现同名标签）；</li>
     *     <li>按 trim + 忽略大小写去重，保留首次出现的写法和顺序；</li>
     *     <li>最多保留 50 个片段（超出部分丢弃）。</li>
     * </ul>
     *
     * @param name 原始标签名，可为 null
     * @return 拆分后的单个标签名列表；无有效片段时返回空列表（调用方应保留原标签，不得据此删除）
     */
    public static List<String> splitLegacyTagNames(String name) {
        List<String> result = new ArrayList<>();
        if (name == null) {
            return result;
        }
        String cleaned = cleanName(name);
        if (cleaned.isEmpty()) {
            return result;
        }
        LinkedHashMap<String, String> unique = new LinkedHashMap<>();
        for (String part : SEPARATOR_RUN.split(cleaned)) {
            String fragment = truncateTagName(cleanName(part));
            if (fragment.isEmpty()) {
                continue;
            }
            String key = fragment.toLowerCase(Locale.ROOT);
            if (unique.putIfAbsent(key, fragment) == null && unique.size() >= MAX_SPLIT_TAGS) {
                break;
            }
        }
        return new ArrayList<>(unique.values());
    }

    /**
     * 名称归一化 key：去不可见字符 + trim（含全角空格/不间断空格）+ 忽略大小写。
     * 用于重名判定、组合片段匹配已有标签；空名称/纯空白返回空串（调用方应跳过，避免把空白名合并到一起）。
     */
    public static String normalizeNameKey(String name) {
        if (name == null) {
            return "";
        }
        String cleaned = cleanName(name);
        return cleaned.toLowerCase(Locale.ROOT);
    }

    /**
     * 去掉零宽字符、BOM、软连字符以及不间断空格（与 CrmCustomerServiceImpl#stripInvisible 口径一致）。
     */
    public static String stripInvisible(String raw) {
        if (raw == null) {
            return null;
        }
        return raw.replaceAll("[\\u200B-\\u200D\\uFEFF\\u00AD]", "")
                .replace('\u00A0', ' ')
                .trim();
    }

    /** 去不可见字符 + trim（使用 Hutool trim，可处理全角空格），null 返回空串 */
    private static String cleanName(String raw) {
        if (raw == null) {
            return "";
        }
        String cleaned = StrUtil.trim(stripInvisible(raw));
        return cleaned == null ? "" : cleaned;
    }

    /** 截断到 {@link #MAX_TAG_NAME_LENGTH} 字符；截断后若尾部是空白再 trim，空白结果返回空串 */
    private static String truncateTagName(String name) {
        String safe = name == null ? "" : name;
        if (safe.length() > MAX_TAG_NAME_LENGTH) {
            safe = safe.substring(0, MAX_TAG_NAME_LENGTH);
        }
        safe = StrUtil.trim(safe);
        return safe == null ? "" : safe;
    }

    /**
     * 组合标签拆分后新建一级标签时使用的颜色：与导入逻辑一致，按 name.hashCode() 对 8 色调色板取模。
     */
    public static String colorForName(String name) {
        String safe = name == null ? "" : name;
        return DEFAULT_PALETTE[Math.floorMod(safe.hashCode(), DEFAULT_PALETTE.length)];
    }

    // ========== tag_ids 归一化 ==========

    /**
     * 归一化一行客户/线索的 tag_ids：
     * <ol>
     *     <li>按 replacements 把组合标签 / 重名标签 id 替换成目标 id 列表（映射优先于原 id）；</li>
     *     <li>过滤掉不在 validIds 中的 id（不存在、已软删除、或本次将要软删除）；</li>
     *     <li>按首次出现顺序去重（LinkedHashSet），忽略 null。</li>
     * </ol>
     *
     * <p>返回的列表始终非 null：输入为空或全部被过滤时返回空列表（调用方写库时应写入空列表而非 null，
     * 因为 MyBatis-Plus updateById 会忽略 null 字段）。顺序/内容未变化时返回与输入相等的列表，调用方据此决定不写库。</p>
     *
     * <p>注意：本方法只做一层映射，不做链式递归；调用方应保证 replacements 的值直接是最终合法 id
     * （重复的组合标签映射到保留组合标签的片段列表，而不是保留组合标签自身的 id）。</p>
     */
    public static List<Long> normalizeTagIds(List<Long> current, Map<Long, List<Long>> replacements, Set<Long> validIds) {
        LinkedHashSet<Long> result = new LinkedHashSet<>();
        if (current == null || current.isEmpty()) {
            return new ArrayList<>();
        }
        Map<Long, List<Long>> safeReplacements = replacements == null ? Map.of() : replacements;
        Set<Long> safeValidIds = validIds == null ? Set.of() : validIds;
        for (Long id : current) {
            if (id == null) {
                continue;
            }
            List<Long> replacement = safeReplacements.get(id);
            if (replacement != null) {
                for (Long replaced : replacement) {
                    if (replaced != null && safeValidIds.contains(replaced)) {
                        result.add(replaced);
                    }
                }
            } else if (safeValidIds.contains(id)) {
                result.add(id);
            }
        }
        return new ArrayList<>(result);
    }

    // ========== 重名规划（保留最小 id） ==========

    /**
     * 规划标签重名合并：同一 parentId（null 视为一级 0）下，名称 trim + 忽略大小写后相同视为重名；
     * 每组保留最小 id，其余 id 映射到保留 id。返回「被合并 id -> 保留 id」，按被合并 id 升序，稳定可测。
     *
     * <p>组 key 含 parentId，因此不同父级下的同名标签不会被合并；名称为空/纯空白的标签不参与（保守跳过）。
     * 组合标签同样参与重名合并（之后由调用方按保留标签的片段做最终映射）。</p>
     */
    public static Map<Long, Long> planDuplicateTagMerges(List<CrmTagDO> tags) {
        Map<TagNameKey, List<CrmTagDO>> groups = new LinkedHashMap<>();
        if (tags != null) {
            for (CrmTagDO tag : tags) {
                if (tag == null || tag.getId() == null) {
                    continue;
                }
                String nameKey = normalizeNameKey(tag.getName());
                if (nameKey.isEmpty()) {
                    continue;
                }
                long parentId = tag.getParentId() == null ? CrmTagDO.PARENT_ID_ROOT : tag.getParentId();
                groups.computeIfAbsent(new TagNameKey(parentId, nameKey), key -> new ArrayList<>()).add(tag);
            }
        }
        TreeMap<Long, Long> merged = new TreeMap<>();
        for (List<CrmTagDO> group : groups.values()) {
            if (group.size() < 2) {
                continue;
            }
            group.sort(Comparator.comparing(CrmTagDO::getId));
            Long keepId = group.get(0).getId();
            for (int i = 1; i < group.size(); i++) {
                Long duplicateId = group.get(i).getId();
                if (!Objects.equals(duplicateId, keepId)) {
                    merged.put(duplicateId, keepId);
                }
            }
        }
        return new LinkedHashMap<>(merged);
    }

    /**
     * 规划客户性质重名合并：同一租户内（入参即单租户数据）名称 trim + 忽略大小写后相同视为重名；
     * 每组保留最小 id，其余 id 映射到保留 id。返回「被合并 id -> 保留 id」，按被合并 id 升序。
     *
     * <p>名称自身包含分隔符的性质不参与重名合并：按保守策略只提示、不拆分、不删除（避免误删正常数据）。
     * 名称为空/纯空白的性质同样不参与。</p>
     */
    public static Map<Long, Long> planDuplicateNatureMerges(List<CrmCustomerNatureDO> natures) {
        Map<String, List<CrmCustomerNatureDO>> groups = new LinkedHashMap<>();
        if (natures != null) {
            for (CrmCustomerNatureDO nature : natures) {
                if (nature == null || nature.getId() == null) {
                    continue;
                }
                if (isCompoundTagName(nature.getName())) {
                    continue;
                }
                String nameKey = normalizeNameKey(nature.getName());
                if (nameKey.isEmpty()) {
                    continue;
                }
                groups.computeIfAbsent(nameKey, key -> new ArrayList<>()).add(nature);
            }
        }
        TreeMap<Long, Long> merged = new TreeMap<>();
        for (List<CrmCustomerNatureDO> group : groups.values()) {
            if (group.size() < 2) {
                continue;
            }
            group.sort(Comparator.comparing(CrmCustomerNatureDO::getId));
            Long keepId = group.get(0).getId();
            for (int i = 1; i < group.size(); i++) {
                Long duplicateId = group.get(i).getId();
                if (!Objects.equals(duplicateId, keepId)) {
                    merged.put(duplicateId, keepId);
                }
            }
        }
        return new LinkedHashMap<>(merged);
    }

    /** 标签重名分组 key：父级编号 + 归一化名称 */
    private record TagNameKey(long parentId, String nameKey) {
    }

}
