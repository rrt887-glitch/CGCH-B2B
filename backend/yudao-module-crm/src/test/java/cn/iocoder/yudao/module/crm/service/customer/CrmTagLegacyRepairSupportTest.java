package cn.iocoder.yudao.module.crm.service.customer;

import cn.iocoder.yudao.module.crm.dal.dataobject.nature.CrmCustomerNatureDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 客户标签历史数据修复纯逻辑单测（不依赖 DB / Spring）：
 * <ul>
 *     <li>组合标签判定：英文逗号、中文逗号、顿号、英文分号、中文分号、换行（\r / \n）；斜杠不算分隔符；</li>
 *     <li>拆分：中英文混合、空段、连续/首尾分隔符、去重（忽略大小写、保留首次写法）、零宽字符、超长截断、最多 50 个；</li>
 *     <li>tag_ids 归一化：组合 -> 多组件替换、悬挂过滤、去重保序、空结果返回空列表；</li>
 *     <li>重名规划：标签同父级保留最小 id（不跨父级）、性质同租户保留最小 id、含分隔符性质不参与；</li>
 *     <li>新建标签调色板与名称哈希取色口径。</li>
 * </ul>
 */
class CrmTagLegacyRepairSupportTest {

    private static CrmTagDO tag(long id, Long parentId, String name) {
        return CrmTagDO.builder().id(id).parentId(parentId).name(name).build();
    }

    private static CrmCustomerNatureDO nature(long id, String name) {
        return CrmCustomerNatureDO.builder().id(id).name(name).build();
    }

    // ========== isCompoundTagName ==========

    @Test
    void 组合标签判定识别五种分隔符且不误判斜杠与普通名称() {
        for (String name : new String[]{"AM9-自用，无WA", "X16-商用，商用--高意向", "A,B", "A、B", "A;B", "A；B", "A，B，C",
                "A\nB", "A\r\nB", "A\rB", "A, B\nC"}) {
            assertTrue(CrmTagLegacyRepairSupport.isCompoundTagName(name), "应判定为组合标签: " + name);
        }
        for (String name : new String[]{null, "", "高意向", "A B", "A\tB", "分销商/批发商", "AM9-自用", "a-b", "A.B"}) {
            assertFalse(CrmTagLegacyRepairSupport.isCompoundTagName(name), "不应判定为组合标签: " + name);
        }
    }

    // ========== splitLegacyTagNames ==========

    @Test
    void 拆分支持中英文逗号顿号分号并保持顺序() {
        assertEquals(List.of("高意向", "VIP", "重点客户", "老客户", "复购", "分销"),
                CrmTagLegacyRepairSupport.splitLegacyTagNames("高意向、VIP, 重点客户，老客户;复购；分销"));
        // 线上实测样本：旧入口粘贴多个标签
        assertEquals(List.of("AM9-自用", "无WA"),
                CrmTagLegacyRepairSupport.splitLegacyTagNames("AM9-自用，无WA"));
        assertEquals(List.of("X16-商用", "商用--高意向"),
                CrmTagLegacyRepairSupport.splitLegacyTagNames("X16-商用，商用--高意向"));
        // Excel 单元格内 Alt+Enter（\r\n / \n / \r）也视为多标签分隔符，可与逗号等混用
        assertEquals(List.of("高意向", "VIP", "重点客户", "老客户", "复购"),
                CrmTagLegacyRepairSupport.splitLegacyTagNames("高意向\r\nVIP\n重点客户\r老客户、复购"));
        assertEquals(List.of("AM9-自用", "无WA", "X16-商用"),
                CrmTagLegacyRepairSupport.splitLegacyTagNames("AM9-自用，\n无WA\r\nX16-商用"));
    }

    @Test
    void 拆分忽略空段连续分隔符与首尾分隔符() {
        assertEquals(List.of("A", "B", "C", "D"),
                CrmTagLegacyRepairSupport.splitLegacyTagNames(" , A ,, ，B、 、C；;D，, "));
        assertTrue(CrmTagLegacyRepairSupport.splitLegacyTagNames(null).isEmpty());
        assertTrue(CrmTagLegacyRepairSupport.splitLegacyTagNames("").isEmpty());
        assertTrue(CrmTagLegacyRepairSupport.splitLegacyTagNames("   ").isEmpty());
        // 纯分隔符（含换行）/ 纯不可见字符：无有效片段（调用方必须保留原标签，不得删除）
        assertTrue(CrmTagLegacyRepairSupport.splitLegacyTagNames(",，、;；").isEmpty());
        assertTrue(CrmTagLegacyRepairSupport.splitLegacyTagNames("\r\n\n\r,，").isEmpty());
        assertTrue(CrmTagLegacyRepairSupport.splitLegacyTagNames("\u200B\uFEFF").isEmpty());
    }

    @Test
    void 拆分去重忽略大小写并保留首次出现写法() {
        assertEquals(List.of("VIP", "高意向"),
                CrmTagLegacyRepairSupport.splitLegacyTagNames("VIP, vip, Vip，高意向、高意向"));
        assertEquals(List.of("am9", "B"),
                CrmTagLegacyRepairSupport.splitLegacyTagNames("am9，AM9；B"));
        // 同一标签用换行与逗号重复出现：仍按 trim + 忽略大小写去重
        assertEquals(List.of("VIP", "高意向"),
                CrmTagLegacyRepairSupport.splitLegacyTagNames("VIP\r\nvip，高意向\n高意向"));
    }

    @Test
    void 拆分去除零宽字符BOM软连字符与不间断空格() {
        assertEquals(List.of("高意向", "VIP"),
                CrmTagLegacyRepairSupport.splitLegacyTagNames("\uFEFF高意向\u200B、\u00ADVIP"));
        // 不间断空格转为普通空格：标签内部保留一个空格，首尾空白被 trim
        assertEquals(List.of("A B", "C"),
                CrmTagLegacyRepairSupport.splitLegacyTagNames("\u00A0A\u00A0B\u00A0, C "));
    }

    @Test
    void 名称归一化去不可见字符并trim忽略大小写() {
        assertEquals("高意向", CrmTagLegacyRepairSupport.normalizeNameKey("\uFEFF 高意向\u200B "));
        assertEquals("vip", CrmTagLegacyRepairSupport.normalizeNameKey("\u3000VIP\u3000"));
        assertEquals("a b", CrmTagLegacyRepairSupport.normalizeNameKey("\u00A0A\u00A0B\u00A0"));
        assertEquals("", CrmTagLegacyRepairSupport.normalizeNameKey(null));
        assertEquals("", CrmTagLegacyRepairSupport.normalizeNameKey(" \u200B "));
        // normalizeNameKey 只做归一化（不拆分），分隔符保留；是否拆分由 isCompoundTagName / splitLegacyTagNames 判断
        assertEquals(",，、", CrmTagLegacyRepairSupport.normalizeNameKey(",，、"));
    }

    @Test
    void 拆分超长名称截断到100字符且截断后去重() {
        List<String> split = CrmTagLegacyRepairSupport.splitLegacyTagNames(
                "A".repeat(150) + "1," + "B".repeat(100) + "2");
        assertEquals(2, split.size());
        assertEquals("A".repeat(100), split.get(0));
        assertEquals("B".repeat(100), split.get(1));

        // 前 100 字符相同、仅第 101 字符不同的两个片段：截断后同名，只保留一个，避免建出重名标签
        List<String> deduped = CrmTagLegacyRepairSupport.splitLegacyTagNames(
                "C".repeat(100) + "x、" + "C".repeat(100) + "y");
        assertEquals(List.of("C".repeat(100)), deduped);
    }

    @Test
    void 拆分最多保留50个片段() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            if (i > 0) {
                sb.append('，');
            }
            sb.append('T').append(i);
        }
        List<String> split = CrmTagLegacyRepairSupport.splitLegacyTagNames(sb.toString());
        assertEquals(50, split.size());
        assertEquals("T0", split.get(0));
        assertEquals("T49", split.get(49));
    }

    // ========== normalizeTagIds ==========

    @Test
    void normalizeTagIds替换组合标签为多个组件并保持原位() {
        Map<Long, List<Long>> replacements = Map.of(5L, List.of(10L, 11L));
        Set<Long> valid = Set.of(1L, 2L, 10L, 11L);
        // 组合标签 5 在原位置展开为 10, 11
        assertEquals(List.of(1L, 10L, 11L, 2L),
                CrmTagLegacyRepairSupport.normalizeTagIds(List.of(1L, 5L, 2L), replacements, valid));
        assertEquals(List.of(10L, 11L, 1L),
                CrmTagLegacyRepairSupport.normalizeTagIds(List.of(5L, 1L), replacements, valid));
    }

    @Test
    void normalizeTagIds过滤悬挂引用且结果为空返回空列表() {
        // 悬挂引用 5、99 被过滤，合法标签 1 保留
        assertEquals(List.of(1L),
                CrmTagLegacyRepairSupport.normalizeTagIds(List.of(5L, 1L, 99L), Map.of(), Set.of(1L)));
        // 全部被过滤：返回空列表而不是 null（调用方需要写空列表清掉悬挂引用）
        List<Long> empty = CrmTagLegacyRepairSupport.normalizeTagIds(List.of(5L), Map.of(), Set.of(1L));
        assertNotNull(empty);
        assertTrue(empty.isEmpty());
        assertTrue(CrmTagLegacyRepairSupport.normalizeTagIds(null, Map.of(), Set.of(1L)).isEmpty());
        assertTrue(CrmTagLegacyRepairSupport.normalizeTagIds(List.of(), Map.of(), Set.of(1L)).isEmpty());
        // 替换后的目标 id 也必须是合法 id，非法目标同样被过滤
        assertEquals(List.of(10L),
                CrmTagLegacyRepairSupport.normalizeTagIds(List.of(5L), Map.of(5L, List.of(10L, 99L)), Set.of(10L)));
        // 映射为空列表：该 id 被移除
        assertTrue(CrmTagLegacyRepairSupport.normalizeTagIds(List.of(5L), Map.of(5L, List.of()), Set.of(5L)).isEmpty());
    }

    @Test
    void normalizeTagIds去重保序且忽略null() {
        assertEquals(List.of(2L, 1L),
                CrmTagLegacyRepairSupport.normalizeTagIds(List.of(2L, 1L, 2L, 1L), Map.of(), Set.of(1L, 2L)));
        // 替换展开后与原已有 id 重复：去重且保持首次出现位置
        assertEquals(List.of(10L, 11L),
                CrmTagLegacyRepairSupport.normalizeTagIds(List.of(10L, 5L), Map.of(5L, List.of(10L, 11L)), Set.of(10L, 11L)));
        List<Long> withNull = new ArrayList<>();
        withNull.add(null);
        withNull.add(1L);
        assertEquals(List.of(1L), CrmTagLegacyRepairSupport.normalizeTagIds(withNull, Map.of(), Set.of(1L)));
    }

    // ========== 重名规划 ==========

    @Test
    void 标签重名合并同一父级保留最小id且不跨父级() {
        List<CrmTagDO> tags = List.of(
                tag(7L, 0L, "VIP"),
                tag(3L, 0L, " vip "),
                tag(5L, 0L, "VIP"),
                tag(9L, 1L, "VIP"),       // 不同父级：不合并
                tag(11L, 0L, "高意向"),
                tag(10L, 0L, "高意向"));
        Map<Long, Long> merged = CrmTagLegacyRepairSupport.planDuplicateTagMerges(tags);
        assertEquals(Map.of(5L, 3L, 7L, 3L, 11L, 10L), merged);
        // 稳定顺序：按被合并 id 升序
        assertEquals(List.of(5L, 7L, 11L), new ArrayList<>(merged.keySet()));
        // 组合标签同名同样合并（保留最小 id；由调用方按保留标签的片段做最终映射）
        assertEquals(Map.of(2L, 1L), CrmTagLegacyRepairSupport.planDuplicateTagMerges(List.of(
                tag(2L, 0L, "A,b"), tag(1L, 0L, "a,B"))));
    }

    @Test
    void 标签重名合并不处理空白名称且空父级视为一级() {
        assertEquals(Map.of(31L, 30L), CrmTagLegacyRepairSupport.planDuplicateTagMerges(List.of(
                tag(31L, 0L, "X"), tag(30L, null, "x"))));
        assertTrue(CrmTagLegacyRepairSupport.planDuplicateTagMerges(List.of(
                tag(20L, 0L, "  "), tag(21L, 0L, ""), tag(22L, 0L, null))).isEmpty());
        assertTrue(CrmTagLegacyRepairSupport.planDuplicateTagMerges(null).isEmpty());
    }

    @Test
    void 性质重名合并保留最小id且含分隔符的性质不参与() {
        List<CrmCustomerNatureDO> natures = List.of(
                nature(6L, "经销商"),
                nature(2L, " 经销商 "),
                nature(4L, "经销商"),
                nature(8L, "生产商"),
                nature(9L, "A、B"),
                nature(10L, "A、B"),
                nature(11L, "a、b"));
        Map<Long, Long> merged = CrmTagLegacyRepairSupport.planDuplicateNatureMerges(natures);
        // 只合并「经销商」重复组；含分隔符的 9/10/11 仅提示、不拆分不删除不合并；8 无重复保留
        assertEquals(Map.of(4L, 2L, 6L, 2L), merged);
        assertEquals(List.of(4L, 6L), new ArrayList<>(merged.keySet()));
        // 标签与性质同名不在本方法内比较：不同名称的性质各自保留
        assertTrue(CrmTagLegacyRepairSupport.planDuplicateNatureMerges(List.of(
                nature(1L, "生产商"), nature(2L, "经销商"))).isEmpty());
        assertTrue(CrmTagLegacyRepairSupport.planDuplicateNatureMerges(List.of(
                nature(3L, "  "), nature(4L, ""), nature(5L, null))).isEmpty());
    }

    // ========== 调色板 ==========

    @Test
    void 调色板与名称哈希取色口径与导入一致() {
        assertArrayEquals(new String[]{"#0071E3", "#34C759", "#FF9500", "#AF52DE", "#5856D6", "#0D9488", "#FF2D55", "#FF3B30"},
                CrmTagLegacyRepairSupport.DEFAULT_PALETTE);
        for (String name : new String[]{"高意向", "AM9-自用", "无WA", "X16-商用", "商用--高意向", "VIP"}) {
            String color = CrmTagLegacyRepairSupport.colorForName(name);
            assertEquals(CrmTagLegacyRepairSupport.DEFAULT_PALETTE[Math.floorMod(name.hashCode(), 8)], color);
            assertTrue(List.of(CrmTagLegacyRepairSupport.DEFAULT_PALETTE).contains(color));
        }
    }

}
