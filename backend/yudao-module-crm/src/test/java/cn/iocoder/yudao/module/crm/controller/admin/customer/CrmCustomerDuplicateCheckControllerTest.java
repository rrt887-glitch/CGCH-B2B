package cn.iocoder.yudao.module.crm.controller.admin.customer;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerDuplicateCheckReqVO;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerDuplicateCheckRespVO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.service.customer.CrmCustomerService;
import cn.iocoder.yudao.module.crm.util.CrmPermissionUtils;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 客户查重预检（POST /crm/customer/check-duplicate）的隐私脱敏单测：
 * <ul>
 *     <li>普通成员：本人负责 / 公海（无负责人）返回真实字段；其他同事负责的客户只返回 masked=true 与占位名称，
 *         不泄露 id / 公司 / 邮箱 / 电话 / WhatsApp / 负责人等任何敏感字段；</li>
 *     <li>管理员：可查看租户内其他同事负责客户的真实字段；</li>
 *     <li>无命中时不查询负责人信息。</li>
 * </ul>
 */
class CrmCustomerDuplicateCheckControllerTest extends BaseMockitoUnitTest {

    @InjectMocks
    private CrmCustomerController controller;

    @Mock
    private CrmCustomerService customerService;
    @Mock
    private AdminUserApi adminUserApi;

    private static CrmCustomerDO hit(long id, Long ownerUserId, String name) {
        return new CrmCustomerDO().setId(id).setOwnerUserId(ownerUserId).setName(name);
    }

    private static AdminUserRespDTO user(long id, String nickname) {
        AdminUserRespDTO user = new AdminUserRespDTO();
        user.setId(id);
        user.setNickname(nickname);
        return user;
    }

    private static CrmCustomerDuplicateCheckReqVO req() {
        CrmCustomerDuplicateCheckReqVO req = new CrmCustomerDuplicateCheckReqVO();
        req.setWhatsapp("+1 415 555 0100");
        return req;
    }

    @Test
    void 普通成员_本人负责与公海客户返回真实字段_其他同事负责客户完整脱敏() throws Exception {
        CrmCustomerDO own = hit(10L, 2L, "Own Client")
                .setCompanyName("Own Co").setEmail("own@example.com").setWhatsapp("+1 415 555 0100")
                .setMobile("+1 415 555 0110").setTelephone("+1 415 555 0120");
        CrmCustomerDO other = hit(11L, 3L, "Other Secret Client")
                .setCompanyName("Secret Co").setEmail("secret@example.com").setWhatsapp("+1 415 555 0101")
                .setMobile("+1 415 555 0111").setTelephone("+1 415 555 0121");
        CrmCustomerDO pool = hit(12L, null, "Pool Client")
                .setCompanyName("Pool Co").setEmail("pool@example.com").setWhatsapp("+1 415 555 0102");
        CrmCustomerDuplicateCheckReqVO req = req();
        when(customerService.checkDuplicateCustomers(req, 2L)).thenReturn(List.of(own, other, pool));
        when(adminUserApi.getUserMap(anyCollection())).thenReturn(Map.of(2L, user(2L, "Me")));

        try (MockedStatic<SecurityFrameworkUtils> security = mockStatic(SecurityFrameworkUtils.class);
             MockedStatic<CrmPermissionUtils> permission = mockStatic(CrmPermissionUtils.class)) {
            security.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(2L);
            permission.when(CrmPermissionUtils::isCrmAdmin).thenReturn(false);

            CommonResult<List<CrmCustomerDuplicateCheckRespVO>> result = controller.checkDuplicate(req);
            List<CrmCustomerDuplicateCheckRespVO> data = result.getData();
            assertEquals(3, data.size());

            // 1) 本人负责：真实字段 + 负责人昵称
            CrmCustomerDuplicateCheckRespVO ownVO = data.get(0);
            assertFalse(ownVO.getMasked());
            assertEquals(10L, ownVO.getId());
            assertEquals("Own Client", ownVO.getName());
            assertEquals("Own Co", ownVO.getCompanyName());
            assertEquals("own@example.com", ownVO.getEmail());
            assertEquals("+1 415 555 0100", ownVO.getWhatsapp());
            assertEquals("+1 415 555 0110", ownVO.getMobile());
            assertEquals("+1 415 555 0120", ownVO.getTelephone());
            assertEquals(2L, ownVO.getOwnerUserId());
            assertEquals("Me", ownVO.getOwnerUserName());

            // 2) 其他同事负责：只返回占位名称 + masked=true，所有敏感字段清空
            CrmCustomerDuplicateCheckRespVO otherVO = data.get(1);
            assertEquals(Boolean.TRUE, otherVO.getMasked());
            assertEquals("已有客户（其他同事负责）", otherVO.getName());
            assertNull(otherVO.getId());
            assertNull(otherVO.getCompanyName());
            assertNull(otherVO.getEmail());
            assertNull(otherVO.getWhatsapp());
            assertNull(otherVO.getMobile());
            assertNull(otherVO.getTelephone());
            assertNull(otherVO.getOwnerUserId());
            assertNull(otherVO.getOwnerUserName());
            // 序列化后也不能出现任何真实敏感值（含客户名/公司/邮箱/电话/负责人）
            String json = new ObjectMapper().writeValueAsString(otherVO);
            for (String secret : List.of("Other Secret Client", "Secret Co", "secret@example.com",
                    "555-0101", "555-0111", "555-0121")) {
                assertFalse(json.contains(secret), "脱敏响应不应包含：" + secret + "，实际=" + json);
            }

            // 3) 公海客户（无负责人）：可返回真实字段，无负责人昵称
            CrmCustomerDuplicateCheckRespVO poolVO = data.get(2);
            assertFalse(poolVO.getMasked());
            assertEquals(12L, poolVO.getId());
            assertEquals("Pool Client", poolVO.getName());
            assertEquals("Pool Co", poolVO.getCompanyName());
            assertEquals("pool@example.com", poolVO.getEmail());
            assertEquals("+1 415 555 0102", poolVO.getWhatsapp());
            assertNull(poolVO.getOwnerUserId());
            assertNull(poolVO.getOwnerUserName());
        }
        // 只解析可展示客户的负责人（2L），不为其他同事（3L）的客户查询负责人信息
        verify(adminUserApi).getUserMap(Set.of(2L));
        verify(customerService).checkDuplicateCustomers(req, 2L);
    }

    @Test
    void 管理员_其他同事负责的客户也返回真实字段与负责人昵称() {
        CrmCustomerDO other = hit(11L, 3L, "Other Client")
                .setCompanyName("Other Co").setEmail("other@example.com").setWhatsapp("+1 415 555 0101");
        CrmCustomerDO pool = hit(12L, null, "Pool Client");
        CrmCustomerDuplicateCheckReqVO req = req();
        when(customerService.checkDuplicateCustomers(req, 1L)).thenReturn(List.of(other, pool));
        when(adminUserApi.getUserMap(anyCollection())).thenReturn(Map.of(3L, user(3L, "Colleague")));

        try (MockedStatic<SecurityFrameworkUtils> security = mockStatic(SecurityFrameworkUtils.class);
             MockedStatic<CrmPermissionUtils> permission = mockStatic(CrmPermissionUtils.class)) {
            security.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(1L);
            permission.when(CrmPermissionUtils::isCrmAdmin).thenReturn(true);

            List<CrmCustomerDuplicateCheckRespVO> data = controller.checkDuplicate(req).getData();
            assertEquals(2, data.size());

            CrmCustomerDuplicateCheckRespVO otherVO = data.get(0);
            assertFalse(otherVO.getMasked());
            assertEquals(11L, otherVO.getId());
            assertEquals("Other Client", otherVO.getName());
            assertEquals("Other Co", otherVO.getCompanyName());
            assertEquals("other@example.com", otherVO.getEmail());
            assertEquals("+1 415 555 0101", otherVO.getWhatsapp());
            assertEquals(3L, otherVO.getOwnerUserId());
            assertEquals("Colleague", otherVO.getOwnerUserName());

            CrmCustomerDuplicateCheckRespVO poolVO = data.get(1);
            assertFalse(poolVO.getMasked());
            assertEquals(12L, poolVO.getId());
            assertEquals("Pool Client", poolVO.getName());
            assertNull(poolVO.getOwnerUserName());
        }
        verify(adminUserApi).getUserMap(Set.of(3L));
    }

    @Test
    void 无命中时返回空列表且不查询负责人信息() {
        CrmCustomerDuplicateCheckReqVO req = req();
        when(customerService.checkDuplicateCustomers(req, 2L)).thenReturn(List.of());

        try (MockedStatic<SecurityFrameworkUtils> security = mockStatic(SecurityFrameworkUtils.class);
             MockedStatic<CrmPermissionUtils> permission = mockStatic(CrmPermissionUtils.class)) {
            security.when(SecurityFrameworkUtils::getLoginUserId).thenReturn(2L);
            permission.when(CrmPermissionUtils::isCrmAdmin).thenReturn(false);

            List<CrmCustomerDuplicateCheckRespVO> data = controller.checkDuplicate(req).getData();
            assertTrue(data.isEmpty());
            permission.verify(CrmPermissionUtils::isCrmAdmin, never());
        }
        verifyNoInteractions(adminUserApi);
        verify(customerService).checkDuplicateCustomers(req, 2L);
    }

}
