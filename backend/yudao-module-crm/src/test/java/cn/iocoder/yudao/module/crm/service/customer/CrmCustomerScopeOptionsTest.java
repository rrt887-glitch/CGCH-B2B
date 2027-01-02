package cn.iocoder.yudao.module.crm.service.customer;

import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerPageReqVO;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerPipelineStatsRespVO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.crm.util.CrmPermissionUtils;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 客户工作台范围按钮（scopeOptions）可用性单测：
 * <ul>
 *     <li>「下属团队」不再因为管理员身份直接置 true，而是对包括管理员在内的所有用户实际查询下属列表；</li>
 *     <li>只有确实有下属才 sub=true；无下属、查询异常都按无下属处理；</li>
 *     <li>「全部」仍只对管理员开放（all=admin）。</li>
 * </ul>
 */
class CrmCustomerScopeOptionsTest extends BaseMockitoUnitTest {

    @InjectMocks
    private CrmCustomerServiceImpl service;
    @Mock
    private CrmCustomerMapper customerMapper;
    @Mock
    private AdminUserApi adminUserApi;

    @BeforeAll
    static void initTableInfo() {
        // CrmCustomerQueryBuilder 的 lambda 列解析依赖 MyBatis-Plus 的 TableInfo 缓存
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), CrmCustomerDO.class);
    }

    @BeforeEach
    void setUp() {
        // 统计查询本身不参与本测试的关注点：统一返回空列表，只观察 scopeOptions
        lenient().when(customerMapper.selectJoinList(eq(CrmCustomerDO.class), any())).thenReturn(Collections.emptyList());
    }

    private CrmCustomerPipelineStatsRespVO.ScopeOptions scopeOptions(boolean admin, Long userId) {
        try (MockedStatic<CrmPermissionUtils> permission = mockStatic(CrmPermissionUtils.class)) {
            permission.when(CrmPermissionUtils::isCrmAdmin).thenReturn(admin);
            // appendPermissionCondition 在静态 mock 下为 no-op，避免依赖 Spring 容器与联表权限
            CrmCustomerPipelineStatsRespVO stats = service.getPipelineStats(new CrmCustomerPageReqVO(), userId);
            return stats.getScopeOptions();
        }
    }

    private static AdminUserRespDTO subordinate(long id) {
        AdminUserRespDTO user = new AdminUserRespDTO();
        user.setId(id);
        return user;
    }

    @Test
    void 管理员无下属_全部可见但下属团队不展示() {
        when(adminUserApi.getUserListBySubordinate(1L)).thenReturn(Collections.emptyList());
        CrmCustomerPipelineStatsRespVO.ScopeOptions options = scopeOptions(true, 1L);
        assertTrue(options.isAll());
        assertFalse(options.isSub(), "管理员没有下属时不应展示下属团队按钮（sceneType=3 会是空列表）");
        assertTrue(options.getSubordinateUserIds().isEmpty());
        verify(adminUserApi).getUserListBySubordinate(1L);
    }

    @Test
    void 管理员有下属_全部与下属团队都展示() {
        when(adminUserApi.getUserListBySubordinate(1L)).thenReturn(List.of(subordinate(2L)));
        CrmCustomerPipelineStatsRespVO.ScopeOptions options = scopeOptions(true, 1L);
        assertTrue(options.isAll());
        assertTrue(options.isSub());
        assertEquals(List.of(2L), options.getSubordinateUserIds());
        verify(adminUserApi).getUserListBySubordinate(1L);
    }

    @Test
    void 普通成员有下属_仅下属团队展示() {
        when(adminUserApi.getUserListBySubordinate(2L)).thenReturn(List.of(subordinate(3L)));
        CrmCustomerPipelineStatsRespVO.ScopeOptions options = scopeOptions(false, 2L);
        assertFalse(options.isAll());
        assertTrue(options.isSub());
        assertEquals(List.of(3L), options.getSubordinateUserIds());
        verify(adminUserApi).getUserListBySubordinate(2L);
    }

    @Test
    void 普通成员无下属_全部与下属团队都不展示() {
        when(adminUserApi.getUserListBySubordinate(2L)).thenReturn(Collections.emptyList());
        CrmCustomerPipelineStatsRespVO.ScopeOptions options = scopeOptions(false, 2L);
        assertFalse(options.isAll());
        assertFalse(options.isSub());
        assertTrue(options.getSubordinateUserIds().isEmpty());
        verify(adminUserApi).getUserListBySubordinate(2L);
    }

    @Test
    void 查询下属异常_按无下属处理且不影响统计返回() {
        when(adminUserApi.getUserListBySubordinate(1L)).thenThrow(new RuntimeException("mock subordinate api down"));
        CrmCustomerPipelineStatsRespVO.ScopeOptions options = scopeOptions(true, 1L);
        assertTrue(options.isAll());
        assertFalse(options.isSub());
        assertTrue(options.getSubordinateUserIds().isEmpty());
        verify(adminUserApi).getUserListBySubordinate(1L);
    }

    @Test
    void 用户为空时不查询下属且不展示() {
        CrmCustomerPipelineStatsRespVO.ScopeOptions options = scopeOptions(false, null);
        assertFalse(options.isAll());
        assertFalse(options.isSub());
        assertTrue(options.getSubordinateUserIds().isEmpty());
    }

}
