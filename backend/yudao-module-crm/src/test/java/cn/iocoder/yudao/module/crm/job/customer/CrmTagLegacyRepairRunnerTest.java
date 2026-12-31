package cn.iocoder.yudao.module.crm.job.customer;

import cn.iocoder.yudao.framework.common.biz.system.tenant.TenantCommonApi;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.crm.dal.dataobject.clue.CrmClueDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.nature.CrmCustomerNatureDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO;
import cn.iocoder.yudao.module.crm.dal.mysql.clue.CrmClueMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.nature.CrmCustomerNatureMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.tag.CrmTagMapper;
import cn.iocoder.yudao.module.crm.service.customer.CrmTagLegacyRepairSupport;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link CrmTagLegacyRepairRunner} 启动修复编排单测（Mapper 全部 Mock，不依赖 DB）：
 * <ul>
 *     <li>租户 173 样本：组合标签拆分（新建片段/复用已有）、客户 621 组合标签展开、客户 507 悬挂引用清空、线索同步清洗；</li>
 *     <li>同父级重名标签、同租户重名性质合并；标签与性质同名互不影响；含分隔符性质只跳过不处理；</li>
 *     <li>无异常数据时零写入（不 insert/update/delete）；</li>
 *     <li>重复的组合标签映射到同一组片段，不形成链/环；</li>
 *     <li>片段复用已有单标签时优先一级、忽略大小写；</li>
 *     <li>拆分后为空（纯分隔符）的组合标签保留不动；</li>
 *     <li>单租户异常不阻断启动与其他租户；</li>
 *     <li>客户/线索按 id 游标分页。</li>
 * </ul>
 */
class CrmTagLegacyRepairRunnerTest extends BaseMockitoUnitTest {

    @InjectMocks
    private CrmTagLegacyRepairRunner runner;

    @Mock
    private TenantCommonApi tenantCommonApi;
    @Mock
    private CrmTagMapper tagMapper;
    @Mock
    private CrmCustomerNatureMapper natureMapper;
    @Mock
    private CrmCustomerMapper customerMapper;
    @Mock
    private CrmClueMapper clueMapper;

    @BeforeAll
    static void initTableInfo() {
        // LambdaQueryWrapperX 的 select / gt / orderByAsc 依赖 MyBatis-Plus 的 lambda 列缓存
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), CrmCustomerDO.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), CrmClueDO.class);
    }

    @BeforeEach
    void setUp() {
        // 默认租户 173、无标签/性质/客户/线索；各用例按需覆盖
        lenient().when(tenantCommonApi.getTenantIdList()).thenReturn(List.of(173L));
        lenient().when(tagMapper.selectListOrdered()).thenReturn(new ArrayList<>());
        lenient().when(natureMapper.selectListOrdered()).thenReturn(new ArrayList<>());
        lenient().when(customerMapper.selectList(any())).thenReturn(new ArrayList<>());
        lenient().when(clueMapper.selectList(any())).thenReturn(new ArrayList<>());
    }

    private static CrmTagDO tag(long id, Long parentId, String name) {
        return CrmTagDO.builder().id(id).parentId(parentId).name(name).sort(0).build();
    }

    private static CrmCustomerNatureDO nature(long id, String name) {
        return CrmCustomerNatureDO.builder().id(id).name(name).sort(0).build();
    }

    private static CrmCustomerDO customer(long id, List<Long> tagIds, Long natureId) {
        return new CrmCustomerDO().setId(id).setTagIds(tagIds).setNatureId(natureId);
    }

    private static CrmClueDO clue(long id, List<Long> tagIds) {
        return new CrmClueDO().setId(id).setTagIds(tagIds);
    }

    /** 模拟自增主键：insert 时依次回填 sequence 起始的 id */
    private void mockTagInsertIds(long start) {
        AtomicLong sequence = new AtomicLong(start);
        doAnswer(invocation -> {
            CrmTagDO created = invocation.getArgument(0);
            created.setId(sequence.getAndIncrement());
            return 1;
        }).when(tagMapper).insert(any(CrmTagDO.class));
    }

    @Test
    void 租户173样本_组合标签拆分并清洗客户线索悬挂引用() {
        when(tagMapper.selectListOrdered()).thenReturn(new ArrayList<>(List.of(
                tag(1L, 0L, "AM9-自用，无WA"),
                tag(2L, 0L, "X16-商用，商用--高意向"),
                tag(3L, 0L, "高意向"),
                tag(4L, 0L, "VIP"))));
        mockTagInsertIds(100L);
        when(natureMapper.selectListOrdered()).thenReturn(new ArrayList<>(List.of(
                nature(1L, "重点"), nature(2L, "普通"))));
        when(customerMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(
                customer(507L, List.of(5L), null),          // 标签 5 已删除：悬挂引用 -> 空列表
                customer(621L, List.of(2L), 1L),            // 组合标签 2 -> 两个片段
                customer(700L, List.of(3L, 4L), 2L),        // 正常数据：不动
                customer(701L, null, 2L))));                // 未设置 tagIds：不动
        when(clueMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(
                clue(1L, List.of(2L, 5L, 3L, 2L)),          // 组合 2 -> 片段；悬挂 5 清除；重复 2 去重
                clue(2L, null))));

        runner.run(null);

        // 组合标签 1、2 各拆出 2 个片段：均新建为一级标签、sort=0、颜色与导入同口径
        ArgumentCaptor<CrmTagDO> insertCaptor = ArgumentCaptor.forClass(CrmTagDO.class);
        verify(tagMapper, times(4)).insert(insertCaptor.capture());
        List<CrmTagDO> created = insertCaptor.getAllValues();
        assertEquals(List.of("AM9-自用", "无WA", "X16-商用", "商用--高意向"),
                created.stream().map(CrmTagDO::getName).toList());
        for (CrmTagDO createdTag : created) {
            assertEquals(CrmTagDO.PARENT_ID_ROOT, createdTag.getParentId());
            assertEquals(0, createdTag.getSort());
            assertEquals(CrmTagLegacyRepairSupport.colorForName(createdTag.getName()), createdTag.getColor());
        }

        // 客户只更新 2 行：507 清成空列表（非 null）；621 展开为新建片段 id [102, 103]
        ArgumentCaptor<CrmCustomerDO> customerCaptor = ArgumentCaptor.forClass(CrmCustomerDO.class);
        verify(customerMapper, times(2)).updateById(customerCaptor.capture());
        Map<Long, CrmCustomerDO> updatedCustomers = customerCaptor.getAllValues().stream()
                .collect(Collectors.toMap(CrmCustomerDO::getId, value -> value));
        CrmCustomerDO c507 = updatedCustomers.get(507L);
        assertNotNull(c507);
        assertNotNull(c507.getTagIds(), "清空标签时必须写入空列表而不是 null");
        assertTrue(c507.getTagIds().isEmpty());
        assertNull(c507.getNatureId());
        assertEquals(List.of(102L, 103L), updatedCustomers.get(621L).getTagIds());
        // 621 的性质未变化：更新实体只带 tagIds，不应重写 natureId
        assertNull(updatedCustomers.get(621L).getNatureId());
        assertNull(updatedCustomers.get(700L));
        assertNull(updatedCustomers.get(701L));

        // 线索只更新 1 行：2,5,3,2 -> 102,103,3
        ArgumentCaptor<CrmClueDO> clueCaptor = ArgumentCaptor.forClass(CrmClueDO.class);
        verify(clueMapper, times(1)).updateById(clueCaptor.capture());
        assertEquals(1L, clueCaptor.getValue().getId());
        assertEquals(List.of(102L, 103L, 3L), clueCaptor.getValue().getTagIds());

        // 软删除组合标签 1、2；正常标签 3、4 不动；性质无重复不删除
        verify(tagMapper).deleteById(1L);
        verify(tagMapper).deleteById(2L);
        verify(tagMapper, never()).deleteById(3L);
        verify(tagMapper, never()).deleteById(4L);
        verify(natureMapper, never()).deleteById(anyLong());
    }

    @Test
    void 重名标签与重名性质分别合并_标签性质同名互不影响_含分隔符性质只跳过() {
        when(tagMapper.selectListOrdered()).thenReturn(new ArrayList<>(List.of(
                tag(10L, 0L, "VIP"),
                tag(11L, 0L, " vip "),        // 重名 -> 10
                tag(12L, 5L, "VIP"),          // 不同父级：保留
                tag(13L, 0L, "生产商"),
                tag(14L, 0L, " 生产商 "))));  // 重名 -> 13
        when(natureMapper.selectListOrdered()).thenReturn(new ArrayList<>(List.of(
                nature(1L, "经销商"),
                nature(2L, " 经销商 "),       // 重名 -> 1
                nature(3L, "生产商"),         // 与标签「生产商」同名：两张表独立，必须保留
                nature(4L, "A、B"),           // 名称含分隔符：只提示，不拆分不删除不参与合并
                nature(5L, "A、B"),
                nature(6L, "a、b"),
                nature(7L, "A\nB"))));        // 换行分隔同样视为组合性质：保留
        when(customerMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(
                customer(1L, List.of(11L, 13L, 14L), 2L),  // 标签 11->10、14->13，去重保序 -> [10,13]；性质 2->1
                customer(2L, List.of(12L), 4L),            // 正常标签 + 含分隔符性质：不动
                customer(3L, null, 5L),                    // 未设置 tagIds + 含分隔符性质：不动
                customer(4L, List.of(13L), 3L))));         // 标签与性质同名数据：不动
        when(clueMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(
                clue(1L, List.of(14L, 11L)))));

        runner.run(null);

        // 没有创建任何标签；只软删除重名标签 11、14（保留最小 id 10、13；不同父级的 12 不合并）
        verify(tagMapper, never()).insert(any(CrmTagDO.class));
        verify(tagMapper).deleteById(11L);
        verify(tagMapper).deleteById(14L);
        verify(tagMapper, never()).deleteById(10L);
        verify(tagMapper, never()).deleteById(12L);
        verify(tagMapper, never()).deleteById(13L);
        // 只软删除重名性质 2；同名性质「生产商」(3) 与含分隔符性质(4,5,6,7) 全部保留
        verify(natureMapper).deleteById(2L);
        verify(natureMapper, never()).deleteById(1L);
        verify(natureMapper, never()).deleteById(3L);
        verify(natureMapper, never()).deleteById(4L);
        verify(natureMapper, never()).deleteById(5L);
        verify(natureMapper, never()).deleteById(6L);
        verify(natureMapper, never()).deleteById(7L);

        // 仅客户 1 更新：一次 updateById 同时写 tagIds 与 natureId
        ArgumentCaptor<CrmCustomerDO> customerCaptor = ArgumentCaptor.forClass(CrmCustomerDO.class);
        verify(customerMapper, times(1)).updateById(customerCaptor.capture());
        CrmCustomerDO updated = customerCaptor.getValue();
        assertEquals(1L, updated.getId());
        assertEquals(List.of(10L, 13L), updated.getTagIds());
        assertEquals(1L, updated.getNatureId());
        // 线索 1：[14,11] -> [13,10]
        ArgumentCaptor<CrmClueDO> clueCaptor = ArgumentCaptor.forClass(CrmClueDO.class);
        verify(clueMapper, times(1)).updateById(clueCaptor.capture());
        assertEquals(List.of(13L, 10L), clueCaptor.getValue().getTagIds());
    }

    @Test
    void 无异常数据时零写入() {
        when(tagMapper.selectListOrdered()).thenReturn(new ArrayList<>(List.of(
                tag(1L, 0L, "高意向"),
                tag(2L, 0L, "VIP"),
                tag(3L, 5L, "VIP"),           // 不同父级，不算重名
                tag(4L, 9L, "子标签"))));
        when(natureMapper.selectListOrdered()).thenReturn(new ArrayList<>(List.of(
                nature(1L, "经销商"), nature(2L, "生产商"), nature(3L, "A、B"))));
        when(customerMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(
                customer(1L, List.of(1L, 2L), 1L),
                customer(2L, null, 2L),
                customer(3L, List.of(), 3L))));
        when(clueMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(
                clue(1L, List.of(2L, 1L)), clue(2L, null), clue(3L, List.of()))));

        runner.run(null);

        verify(tagMapper, never()).insert(any(CrmTagDO.class));
        verify(tagMapper, never()).deleteById(anyLong());
        verify(natureMapper, never()).insert(any(CrmCustomerNatureDO.class));
        verify(natureMapper, never()).deleteById(anyLong());
        verify(customerMapper, never()).updateById(any(CrmCustomerDO.class));
        verify(clueMapper, never()).updateById(any(CrmClueDO.class));
    }

    @Test
    void 重复的组合标签映射到同一组片段且不形成映射环() {
        when(tagMapper.selectListOrdered()).thenReturn(new ArrayList<>(List.of(
                tag(10L, 0L, "A,B"),
                tag(20L, 0L, "a,b"))));       // 与 10 重名（忽略大小写）：保留 10，20 映射到 10
        mockTagInsertIds(30L);
        when(customerMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(
                customer(1L, List.of(20L, 10L), null))));
        when(clueMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(
                clue(1L, List.of(20L)))));

        runner.run(null);

        // 只按保留的组合标签 10 拆分：创建 A(30)、B(31)，不重复创建
        ArgumentCaptor<CrmTagDO> insertCaptor = ArgumentCaptor.forClass(CrmTagDO.class);
        verify(tagMapper, times(2)).insert(insertCaptor.capture());
        assertEquals(List.of("A", "B"),
                insertCaptor.getAllValues().stream().map(CrmTagDO::getName).toList());
        // 20 直接映射到片段 [30,31]，而不是链式映射到 10
        ArgumentCaptor<CrmCustomerDO> customerCaptor = ArgumentCaptor.forClass(CrmCustomerDO.class);
        verify(customerMapper, times(1)).updateById(customerCaptor.capture());
        assertEquals(List.of(30L, 31L), customerCaptor.getValue().getTagIds());
        ArgumentCaptor<CrmClueDO> clueCaptor = ArgumentCaptor.forClass(CrmClueDO.class);
        verify(clueMapper, times(1)).updateById(clueCaptor.capture());
        assertEquals(List.of(30L, 31L), clueCaptor.getValue().getTagIds());
        // 保留的组合标签 10 与重复的组合标签 20 都软删除
        verify(tagMapper).deleteById(10L);
        verify(tagMapper).deleteById(20L);
    }

    @Test
    void 组合片段复用已有单标签时优先一级并忽略大小写() {
        when(tagMapper.selectListOrdered()).thenReturn(new ArrayList<>(List.of(
                tag(1L, 0L, "高意向"),
                tag(2L, 9L, "高意向"),          // 非一级同名标签：仅在没有一级同名时才会用
                tag(4L, 0L, "VIP"),
                tag(5L, 0L, "高意向、vip"),     // 片段「高意向」应复用一级 1，「vip」复用一级 4（忽略大小写）
                tag(6L, 0L, "小语种"),
                tag(7L, 9L, "小语种"),          // 非一级同名（不同父级不与 6 合并）
                tag(8L, 0L, "小语种、VIP"))));  // 片段「小语种」无一级同名 -> 复用非一级 6；「VIP」-> 4
        when(customerMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(
                customer(1L, List.of(5L, 8L, 6L, 2L), null))));
        when(clueMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(
                clue(1L, List.of(8L, 5L)))));

        runner.run(null);

        // 所有片段都有可复用的已有单标签，不新建
        verify(tagMapper, never()).insert(any(CrmTagDO.class));
        ArgumentCaptor<CrmCustomerDO> customerCaptor = ArgumentCaptor.forClass(CrmCustomerDO.class);
        verify(customerMapper, times(1)).updateById(customerCaptor.capture());
        // 5->[1,4]、8->[6,4]，再保留 6、2，去重保序 -> [1,4,6,2]
        assertEquals(List.of(1L, 4L, 6L, 2L), customerCaptor.getValue().getTagIds());
        ArgumentCaptor<CrmClueDO> clueCaptor = ArgumentCaptor.forClass(CrmClueDO.class);
        verify(clueMapper, times(1)).updateById(clueCaptor.capture());
        // 8->[6,4]、5->[1,4] -> [6,4,1]
        assertEquals(List.of(6L, 4L, 1L), clueCaptor.getValue().getTagIds());
        // 组合标签 5、8 软删除；被复用的 1、2、4、6、7 保留
        verify(tagMapper).deleteById(5L);
        verify(tagMapper).deleteById(8L);
        verify(tagMapper, never()).deleteById(1L);
        verify(tagMapper, never()).deleteById(2L);
        verify(tagMapper, never()).deleteById(4L);
        verify(tagMapper, never()).deleteById(6L);
        verify(tagMapper, never()).deleteById(7L);
    }

    @Test
    void 组合标签拆分后无有效片段时保留原标签和引用不写入() {
        when(tagMapper.selectListOrdered()).thenReturn(new ArrayList<>(List.of(
                tag(1L, 0L, ",，、;；\r\n"))));
        when(customerMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(
                customer(1L, List.of(1L), null))));
        when(clueMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(
                clue(1L, List.of(1L)))));

        runner.run(null);

        verify(tagMapper, never()).insert(any(CrmTagDO.class));
        verify(tagMapper, never()).deleteById(anyLong());
        verify(customerMapper, never()).updateById(any(CrmCustomerDO.class));
        verify(clueMapper, never()).updateById(any(CrmClueDO.class));
    }

    @Test
    void 单租户失败不阻断启动与其他租户修复() {
        when(tenantCommonApi.getTenantIdList()).thenReturn(List.of(173L, 174L));
        // 租户 173 读标签抛异常（模拟 DB 抖动）；租户 174 正常，含一个组合标签
        when(tagMapper.selectListOrdered())
                .thenThrow(new RuntimeException("mock db down"))
                .thenReturn(new ArrayList<>(List.of(tag(1L, 0L, "A,B"))));
        mockTagInsertIds(50L);
        when(customerMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(
                customer(1L, List.of(1L), null))));

        assertDoesNotThrow(() -> runner.run(null));

        // 租户 174 继续完成修复：创建 A(50)、B(51)，客户 1 组合标签展开为 [50,51]
        verify(tagMapper, times(2)).insert(any(CrmTagDO.class));
        ArgumentCaptor<CrmCustomerDO> customerCaptor = ArgumentCaptor.forClass(CrmCustomerDO.class);
        verify(customerMapper, times(1)).updateById(customerCaptor.capture());
        assertEquals(1L, customerCaptor.getValue().getId());
        assertEquals(List.of(50L, 51L), customerCaptor.getValue().getTagIds());
        verify(tagMapper).deleteById(1L);
    }

    @Test
    void 客户与线索按id游标分页处理超过一页的数据() {
        when(tagMapper.selectListOrdered()).thenReturn(new ArrayList<>(List.of(tag(1L, 0L, "VIP"))));
        List<CrmCustomerDO> firstCustomerPage = new ArrayList<>();
        for (long id = 1; id <= 500; id++) {
            firstCustomerPage.add(customer(id, List.of(1L), null));
        }
        List<CrmCustomerDO> secondCustomerPage = new ArrayList<>(List.of(
                customer(501L, List.of(99L), null)));   // 悬挂引用 -> 空列表
        when(customerMapper.selectList(any())).thenReturn(firstCustomerPage).thenReturn(secondCustomerPage);
        List<CrmClueDO> firstCluePage = new ArrayList<>();
        for (long id = 1; id <= 500; id++) {
            firstCluePage.add(clue(id, List.of(1L)));
        }
        List<CrmClueDO> secondCluePage = new ArrayList<>(List.of(
                clue(501L, List.of(1L, 99L))));          // 清除悬挂 99，保留 1
        when(clueMapper.selectList(any())).thenReturn(firstCluePage).thenReturn(secondCluePage);

        runner.run(null);

        verify(customerMapper, times(2)).selectList(any());
        verify(clueMapper, times(2)).selectList(any());
        // 第一页 500 行全部合法不写；第二页只更新 501
        ArgumentCaptor<CrmCustomerDO> customerCaptor = ArgumentCaptor.forClass(CrmCustomerDO.class);
        verify(customerMapper, times(1)).updateById(customerCaptor.capture());
        assertEquals(501L, customerCaptor.getValue().getId());
        assertNotNull(customerCaptor.getValue().getTagIds());
        assertTrue(customerCaptor.getValue().getTagIds().isEmpty());
        ArgumentCaptor<CrmClueDO> clueCaptor = ArgumentCaptor.forClass(CrmClueDO.class);
        verify(clueMapper, times(1)).updateById(clueCaptor.capture());
        assertEquals(501L, clueCaptor.getValue().getId());
        assertEquals(List.of(1L), clueCaptor.getValue().getTagIds());
        verify(tagMapper, never()).insert(any(CrmTagDO.class));
        verify(tagMapper, never()).deleteById(anyLong());
    }

}
