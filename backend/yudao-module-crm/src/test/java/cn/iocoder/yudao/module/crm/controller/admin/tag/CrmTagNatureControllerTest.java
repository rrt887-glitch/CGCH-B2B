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
import static org.mockito.ArgumentMatchers.argThat;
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
        when(customerMapper.selectList(any())).thenReturn(List.of(
                new CrmCustomerDO().setId(1L).setTagIds(new ArrayList<>(List.of(5L, 7L, 5L))),
                new CrmCustomerDO().setId(2L).setTagIds(new ArrayList<>(List.of(9L)))));
        when(clueMapper.selectList(any())).thenReturn(List.of(
                new CrmClueDO().setId(3L).setTagIds(new ArrayList<>(List.of(5L, 8L)))));

        CommonResult<Boolean> result = tagController.delete(5L);
        assertEquals(true, result.getData());
        verify(customerMapper).updateById(argThat((CrmCustomerDO c) ->
                c.getId() == 1L && c.getTagIds().equals(List.of(7L))));
        verify(customerMapper, never()).updateById(argThat((CrmCustomerDO c) -> c.getId() == 2L));
        verify(clueMapper).updateById(argThat((CrmClueDO c) ->
                c.getId() == 3L && c.getTagIds().equals(List.of(8L))));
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

}
