package cn.iocoder.yudao.module.crm.controller.admin.tag;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.crm.controller.admin.nature.CrmCustomerNatureController;
import cn.iocoder.yudao.module.crm.controller.admin.tag.vo.CrmTagSaveReqVO;
import cn.iocoder.yudao.module.crm.dal.dataobject.clue.CrmClueDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO;
import cn.iocoder.yudao.module.crm.dal.mysql.clue.CrmClueMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.nature.CrmCustomerNatureMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.tag.CrmTagMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 客户标签 / 客户性质管理入口：
 * 单个标签/单个性质名称不能是「逗号/顿号拼接的多值串」；删除标签时同步清理客户、线索引用。
 */
class CrmTagNatureControllerTest extends BaseMockitoUnitTest {

    @InjectMocks
    private CrmTagController tagController;
    @InjectMocks
    private CrmCustomerNatureController natureController;
    @Mock
    private CrmTagMapper tagMapper;
    @Mock
    private CrmCustomerNatureMapper natureMapper;
    @Mock
    private CrmCustomerMapper customerMapper;
    @Mock
    private CrmClueMapper clueMapper;

    @Test
    void 标签名称包含分隔符时拒绝创建() {
        CrmTagSaveReqVO req = new CrmTagSaveReqVO();
        req.setName("高意向、VIP");
        req.setParentId(0L);
        ServiceException ex = assertThrows(ServiceException.class, () -> tagController.create(req));
        assertEquals(400, ex.getCode());
        assertTrue(ex.getMessage().contains("不能包含"));
        verifyNoInteractions(tagMapper);
    }

    @Test
    void 标签名称包含换行时也拒绝创建_避免重启修复器误拆分() {
        for (String name : List.of("高意向\nVIP", "高意向\r\nVIP")) {
            CrmTagSaveReqVO req = new CrmTagSaveReqVO();
            req.setName(name);
            req.setParentId(0L);
            ServiceException ex = assertThrows(ServiceException.class, () -> tagController.create(req));
            assertEquals(400, ex.getCode());
            assertTrue(ex.getMessage().contains("换行"));
        }
        verifyNoInteractions(tagMapper);
    }

    @Test
    void 标签名称首尾空格去除后再创建() {
        when(tagMapper.insert(any(CrmTagDO.class))).thenAnswer(invocation -> {
            CrmTagDO tag = invocation.getArgument(0);
            tag.setId(9L);
            return 1;
        });
        CrmTagSaveReqVO req = new CrmTagSaveReqVO();
        req.setName("  VIP  ");
        req.setParentId(0L);
        req.setColor("#0071E3");
        CommonResult<Long> result = tagController.create(req);
        assertEquals(9L, result.getData());
        ArgumentCaptor<CrmTagDO> captor = ArgumentCaptor.forClass(CrmTagDO.class);
        verify(tagMapper).insert(captor.capture());
        assertEquals("VIP", captor.getValue().getName());
        assertEquals(0L, captor.getValue().getParentId());
    }

    @Test
    void 删除标签同步清理客户和线索引用() {
        when(tagMapper.selectById(5L)).thenReturn(new CrmTagDO().setId(5L));
        when(tagMapper.selectCountByParentId(5L)).thenReturn(0L);
        // 初始只查命中该标签的行号，再按行号读取最新快照并做条件更新
        when(customerMapper.selectList(any())).thenReturn(List.of(new CrmCustomerDO().setId(1L)));
        when(customerMapper.selectById(1L)).thenReturn(
                new CrmCustomerDO().setId(1L).setTagIds(new ArrayList<>(List.of(5L, 7L, 5L))));
        when(customerMapper.updateTagIdsIfUnchanged(1L, "7", "5,7,5")).thenReturn(1);
        when(clueMapper.selectList(any())).thenReturn(List.of(new CrmClueDO().setId(3L)));
        when(clueMapper.selectById(3L)).thenReturn(
                new CrmClueDO().setId(3L).setTagIds(new ArrayList<>(List.of(5L, 8L))));
        when(clueMapper.updateTagIdsIfUnchanged(3L, "8", "5,8")).thenReturn(1);

        CommonResult<Boolean> result = tagController.delete(5L);
        assertEquals(true, result.getData());
        verify(customerMapper).updateTagIdsIfUnchanged(1L, "7", "5,7,5");
        verify(customerMapper, never()).updateTagIdsIfUnchanged(2L, "9", "9");
        verify(clueMapper).updateTagIdsIfUnchanged(3L, "8", "5,8");
        verify(customerMapper, never()).updateById(any(CrmCustomerDO.class));
        verify(clueMapper, never()).updateById(any(CrmClueDO.class));
        verify(tagMapper).deleteById(5L);
    }

    @Test
    void 删除标签遇到并发新增标签时会重试并保留新标签() {
        when(tagMapper.selectById(5L)).thenReturn(new CrmTagDO().setId(5L));
        when(tagMapper.selectCountByParentId(5L)).thenReturn(0L);
        when(customerMapper.selectList(any())).thenReturn(List.of(new CrmCustomerDO().setId(1L)));
        // 第一次读到的快照是 [5,7]，但条件更新落空（说明期间被别人改过）；第二次读到 [5,7,9]
        when(customerMapper.selectById(1L))
                .thenReturn(new CrmCustomerDO().setId(1L).setTagIds(new ArrayList<>(List.of(5L, 7L))))
                .thenReturn(new CrmCustomerDO().setId(1L).setTagIds(new ArrayList<>(List.of(5L, 7L, 9L))));
        when(customerMapper.updateTagIdsIfUnchanged(1L, "7", "5,7")).thenReturn(0);
        when(customerMapper.updateTagIdsIfUnchanged(1L, "7,9", "5,7,9")).thenReturn(1);
        when(clueMapper.selectList(any())).thenReturn(List.of());

        tagController.delete(5L);

        verify(customerMapper).updateTagIdsIfUnchanged(1L, "7", "5,7");
        verify(customerMapper).updateTagIdsIfUnchanged(1L, "7,9", "5,7,9");
        verify(tagMapper).deleteById(5L);
    }

    @Test
    void 客户性质名称包含分隔符时拒绝创建() {
        CrmCustomerNatureController.SaveReq req = new CrmCustomerNatureController.SaveReq();
        req.setName("经销商、批发商");
        ServiceException ex = assertThrows(ServiceException.class, () -> natureController.create(req));
        assertEquals(400, ex.getCode());
        assertTrue(ex.getMessage().contains("单选"));
        verifyNoInteractions(natureMapper);
    }

    @Test
    void 客户性质名称包含换行时也拒绝创建() {
        CrmCustomerNatureController.SaveReq req = new CrmCustomerNatureController.SaveReq();
        req.setName("经销商\n批发商");
        ServiceException ex = assertThrows(ServiceException.class, () -> natureController.create(req));
        assertEquals(400, ex.getCode());
        assertTrue(ex.getMessage().contains("换行"));
        verifyNoInteractions(natureMapper);
    }

}
