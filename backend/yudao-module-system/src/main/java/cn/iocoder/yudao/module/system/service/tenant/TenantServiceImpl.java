package cn.iocoder.yudao.module.system.service.tenant;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.lang.Assert;
import cn.hutool.core.util.ObjectUtil;
import cn.iocoder.yudao.framework.common.enums.CommonStatusEnum;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.collection.CollectionUtils;
import cn.iocoder.yudao.framework.common.util.date.DateUtils;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.datapermission.core.annotation.DataPermission;
import cn.iocoder.yudao.framework.tenant.config.TenantProperties;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.system.api.tenant.TenantCreatedEvent;
import cn.iocoder.yudao.module.system.controller.admin.permission.vo.role.RoleSaveReqVO;
import cn.iocoder.yudao.module.system.controller.admin.tenant.vo.tenant.TenantConsoleRespVO;
import cn.iocoder.yudao.module.system.controller.admin.tenant.vo.tenant.TenantPageReqVO;
import cn.iocoder.yudao.module.system.controller.admin.tenant.vo.tenant.TenantSaveReqVO;
import cn.iocoder.yudao.module.system.convert.tenant.TenantConvert;
import cn.iocoder.yudao.module.system.dal.dataobject.permission.MenuDO;
import cn.iocoder.yudao.module.system.dal.dataobject.permission.RoleDO;
import cn.iocoder.yudao.module.system.dal.dataobject.tenant.TenantDO;
import cn.iocoder.yudao.module.system.dal.dataobject.tenant.TenantPackageDO;
import cn.iocoder.yudao.module.system.dal.dataobject.user.AdminUserDO;
import cn.iocoder.yudao.module.system.dal.mysql.tenant.TenantMapper;
import cn.iocoder.yudao.module.system.enums.permission.DataScopeEnum;
import cn.iocoder.yudao.module.system.enums.permission.RoleCodeEnum;
import cn.iocoder.yudao.module.system.enums.permission.RoleTypeEnum;
import cn.iocoder.yudao.module.system.service.permission.MenuService;
import cn.iocoder.yudao.module.system.service.permission.PermissionService;
import cn.iocoder.yudao.module.system.service.permission.RoleService;
import cn.iocoder.yudao.module.system.service.tenant.handler.TenantInfoHandler;
import cn.iocoder.yudao.module.system.service.tenant.handler.TenantMenuHandler;
import cn.iocoder.yudao.module.system.service.user.AdminUserService;
import com.baomidou.dynamic.datasource.annotation.DSTransactional;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.system.enums.ErrorCodeConstants.*;
import static java.util.Collections.singleton;

/**
 * 租户 Service 实现类
 *
 * @author 芋道源码
 */
@Service
@Validated
@Slf4j
public class TenantServiceImpl implements TenantService {

    @SuppressWarnings("SpringJavaAutowiredFieldsWarningInspection")
    @Autowired(required = false) // 由于 yudao.tenant.enable 配置项，可以关闭多租户的功能，所以这里只能不强制注入
    private TenantProperties tenantProperties;

    @Resource
    private TenantMapper tenantMapper;

    @Resource
    private TenantPackageService tenantPackageService;
    @Resource
    @Lazy // 延迟，避免循环依赖报错
    private AdminUserService userService;
    @Resource
    private RoleService roleService;
    @Resource
    private MenuService menuService;
    @Resource
    private PermissionService permissionService;
    @Resource
    private ApplicationEventPublisher applicationEventPublisher;
    @Resource
    @Lazy
    private cn.iocoder.yudao.framework.tenant.core.service.TenantFrameworkService tenantFrameworkService;

    @Override
    public List<Long> getTenantIdList() {
        // 仅返回启用且未过期的租户，保证 @TenantJob 定时任务自动跳过已停用/已到期租户
        List<TenantDO> tenants = tenantMapper.selectList();
        return tenants.stream()
                .filter(t -> CommonStatusEnum.isEnable(t.getStatus()) && !DateUtils.isExpired(t.getExpireTime()))
                .map(TenantDO::getId)
                .toList();
    }

    @Override
    public void validTenant(Long id) {
        TenantDO tenant = getTenant(id);
        if (tenant == null) {
            throw exception(TENANT_NOT_EXISTS);
        }
        if (tenant.getStatus().equals(CommonStatusEnum.DISABLE.getStatus())) {
            throw exception(TENANT_DISABLE, tenant.getName());
        }
        if (DateUtils.isExpired(tenant.getExpireTime())) {
            throw exception(TENANT_EXPIRE, tenant.getName());
        }
    }

    @Override
    @DSTransactional // 多数据源，使用 @DSTransactional 保证本地事务，以及数据源的切换
    @DataPermission(enable = false) // 参见 https://gitee.com/zhijiantianya/ruoyi-vue-pro/pulls/1154 说明
    public Long createTenant(TenantSaveReqVO createReqVO) {
        // 校验租户名称是否重复
        validTenantNameDuplicate(createReqVO.getName(), null);
        // 校验租户域名是否重复
        validTenantWebsiteDuplicate(createReqVO.getWebsites(), null);
        // 校验套餐被禁用
        TenantPackageDO tenantPackage = tenantPackageService.validTenantPackage(createReqVO.getPackageId());
        // 预设的 3 套默认角色（业务员、运营、业务员+运营）以平台租户里的同名模板角色为准，再与租户套餐取交集
        Map<String, Set<Long>> presetTemplateMenus = getPresetTemplateMenuIds();

        // 创建租户
        TenantDO tenant = BeanUtils.toBean(createReqVO, TenantDO.class);
        tenantMapper.insert(tenant);
        // 创建租户的管理员
        TenantUtils.execute(tenant.getId(), () -> {
            // 创建角色
            Long roleId = createRole(tenantPackage);
            // 创建用户，并分配角色
            Long userId = createUser(roleId, createReqVO);
            // 创建 3 套预设默认角色：业务员、运营、业务员+运营（均默认仅看自己负责的数据）
            createPresetRoles(tenantPackage, presetTemplateMenus);
            // 修改租户的管理员
            tenantMapper.updateById(new TenantDO().setId(tenant.getId()).setContactUserId(userId));
            // 通知其他模块准备新公司的初始数据
            applicationEventPublisher.publishEvent(new TenantCreatedEvent(tenant.getId(), userId));
        });
        if (tenantFrameworkService != null) {
            tenantFrameworkService.invalidate(tenant.getId());
        }
        return tenant.getId();
    }

    /** 客户公司预设的 3 套默认角色编码（前端按编码识别，租户管理员可调整权限但不可删除） */
    public static final String MEMBER_ROLE_CODE = "cgch_sales";
    public static final String OPS_ROLE_CODE = "cgch_ops";
    public static final String SALES_OPS_ROLE_CODE = "cgch_sales_ops";

    private Map<String, Set<Long>> getPresetTemplateMenuIds() {
        Map<String, Set<Long>> map = new HashMap<>();
        List<RoleDO> platformRoles = roleService.getRoleList();
        for (String code : List.of(MEMBER_ROLE_CODE, OPS_ROLE_CODE, SALES_OPS_ROLE_CODE)) {
            Set<Long> menus = platformRoles.stream()
                    .filter(r -> code.equals(r.getCode()))
                    .findFirst()
                    .map(r -> permissionService.getRoleMenuListByRoleId(r.getId()))
                    .orElseGet(() -> {
                        log.warn("[getPresetTemplateMenuIds][平台里没有编码为 {} 的预设角色模板]", code);
                        return Collections.emptySet();
                    });
            map.put(code, menus);
        }
        return map;
    }

    private void createPresetRoles(TenantPackageDO tenantPackage, Map<String, Set<Long>> templateMenus) {
        createPresetRole(tenantPackage, MEMBER_ROLE_CODE, "业务员", 1,
                "系统预设：日常接待、跟进客户与商机订单；仅看自己负责的客资与会话", templateMenus.get(MEMBER_ROLE_CODE));
        createPresetRole(tenantPackage, OPS_ROLE_CODE, "运营", 2,
                "系统预设：客资导入导出、公海分配与渠道号码维护；仅看自己负责的客资与会话", templateMenus.get(OPS_ROLE_CODE));
        createPresetRole(tenantPackage, SALES_OPS_ROLE_CODE, "业务员+运营", 3,
                "系统预设：兼具业务员与运营全部权限；仅看自己负责的客资与会话", templateMenus.get(SALES_OPS_ROLE_CODE));
    }

    private void createPresetRole(TenantPackageDO tenantPackage, String code, String name, int sort,
                                  String remark, Set<Long> templateMenuIds) {
        RoleSaveReqVO reqVO = new RoleSaveReqVO();
        reqVO.setName(name).setCode(code).setSort(sort).setRemark(remark);
        Long roleId = roleService.createRole(reqVO, RoleTypeEnum.SYSTEM.getType(), DataScopeEnum.SELF.getScope());
        permissionService.assignRoleMenu(roleId,
                CollUtil.intersectionDistinct(CollUtil.emptyIfNull(templateMenuIds), tenantPackage.getMenuIds()));
    }

    @Override
    @DataPermission(enable = false)
    public PageResult<TenantConsoleRespVO> getTenantConsolePage(TenantPageReqVO pageReqVO) {
        PageResult<TenantDO> page = tenantMapper.selectPage(pageReqVO);
        List<TenantConsoleRespVO> list = new ArrayList<>(page.getList().size());
        for (TenantDO tenant : page.getList()) {
            TenantConsoleRespVO vo = BeanUtils.toBean(tenant, TenantConsoleRespVO.class);
            vo.setPlatform(isSystemTenant(tenant));
            if (!Boolean.TRUE.equals(vo.getPlatform())) {
                TenantPackageDO pkg = tenantPackageService.getTenantPackage(tenant.getPackageId());
                vo.setPackageName(pkg != null ? pkg.getName() : null);
            } else {
                vo.setPackageName("平台（全部权限）");
            }
            // 只读开户信息：管理员账号、已建账号数（在该公司内统计，不读取任何业务数据）
            TenantUtils.execute(tenant.getId(), () -> {
                vo.setUsedAccountCount(userService.getUserCountInCurrentTenant());
                if (tenant.getContactUserId() != null) {
                    AdminUserDO admin = userService.getUser(tenant.getContactUserId());
                    if (admin != null) {
                        vo.setAdminUsername(admin.getUsername());
                        vo.setAdminNickname(admin.getNickname());
                    }
                }
            });
            list.add(vo);
        }
        return new PageResult<>(list, page.getTotal());
    }

    private Long createUser(Long roleId, TenantSaveReqVO createReqVO) {
        // 创建用户
        Long userId = userService.createUser(TenantConvert.INSTANCE.convert02(createReqVO));
        // 分配角色
        permissionService.assignUserRole(userId, singleton(roleId));
        return userId;
    }

    private Long createRole(TenantPackageDO tenantPackage) {
        // 创建角色
        RoleSaveReqVO reqVO = new RoleSaveReqVO();
        reqVO.setName(RoleCodeEnum.TENANT_ADMIN.getName()).setCode(RoleCodeEnum.TENANT_ADMIN.getCode())
                .setSort(0).setRemark("系统自动生成");
        Long roleId = roleService.createRole(reqVO, RoleTypeEnum.SYSTEM.getType());
        // 分配权限
        permissionService.assignRoleMenu(roleId, tenantPackage.getMenuIds());
        return roleId;
    }

    @Override
    @DSTransactional // 多数据源，使用 @DSTransactional 保证本地事务，以及数据源的切换
    public void updateTenant(TenantSaveReqVO updateReqVO) {
        // 校验存在
        TenantDO tenant = validateUpdateTenant(updateReqVO.getId());
        // 校验租户名称是否重复
        validTenantNameDuplicate(updateReqVO.getName(), updateReqVO.getId());
        // 校验租户域名是否重复
        validTenantWebsiteDuplicate(updateReqVO.getWebsites(), updateReqVO.getId());
        // 校验套餐被禁用
        TenantPackageDO tenantPackage = tenantPackageService.validTenantPackage(updateReqVO.getPackageId());

        // 更新租户
        TenantDO updateObj = BeanUtils.toBean(updateReqVO, TenantDO.class);
        tenantMapper.updateById(updateObj);
        // 立即失效租户状态缓存，避免停用/调早到期时间后仍有 1 分钟放行窗口
        if (tenantFrameworkService != null) {
            tenantFrameworkService.invalidate(tenant.getId());
        }
        // 如果套餐发生变化，则修改其角色的权限
        if (ObjectUtil.notEqual(tenant.getPackageId(), updateReqVO.getPackageId())) {
            updateTenantRoleMenu(tenant.getId(), tenantPackage.getMenuIds());
        }
    }

    @Override
    public void resetTenantAdminPassword(Long id, String password) {
        TenantDO tenant = validateUpdateTenant(id);
        if (tenant.getContactUserId() == null) {
            throw exception(TENANT_NOT_EXISTS);
        }
        TenantUtils.execute(tenant.getId(), () -> userService.updateUserPassword(tenant.getContactUserId(), password));
    }

    private void validTenantNameDuplicate(String name, Long id) {
        TenantDO tenant = tenantMapper.selectByName(name);
        if (tenant == null) {
            return;
        }
        // 如果 id 为空，说明不用比较是否为相同名字的租户
        if (id == null) {
            throw exception(TENANT_NAME_DUPLICATE, name);
        }
        if (!tenant.getId().equals(id)) {
            throw exception(TENANT_NAME_DUPLICATE, name);
        }
    }

    private void validTenantWebsiteDuplicate(List<String> websites, Long excludeId) {
        if (CollUtil.isEmpty(websites)) {
            return;
        }
        websites.forEach(website -> {
            List<TenantDO> tenants = tenantMapper.selectListByWebsite(website);
            if (excludeId != null) {
                tenants.removeIf(tenant -> tenant.getId().equals(excludeId));
            }
            if (CollUtil.isNotEmpty(tenants)) {
                throw exception(TENANT_WEBSITE_DUPLICATE, website);
            }
        });
    }

    @Override
    @DSTransactional
    public void updateTenantRoleMenu(Long tenantId, Set<Long> menuIds) {
        TenantUtils.execute(tenantId, () -> {
            // 获得所有角色
            List<RoleDO> roles = roleService.getRoleList();
            roles.forEach(role -> Assert.isTrue(tenantId.equals(role.getTenantId()), "角色({}/{}) 租户不匹配",
                    role.getId(), role.getTenantId(), tenantId)); // 兜底校验
            // 重新分配每个角色的权限
            roles.forEach(role -> {
                // 如果是租户管理员，重新分配其权限为租户套餐的权限
                if (Objects.equals(role.getCode(), RoleCodeEnum.TENANT_ADMIN.getCode())) {
                    permissionService.assignRoleMenu(role.getId(), menuIds);
                    log.info("[updateTenantRoleMenu][租户管理员({}/{}) 的权限修改为({})]", role.getId(), role.getTenantId(), menuIds);
                    return;
                }
                // 如果是其他角色，则去掉超过套餐的权限
                Set<Long> roleMenuIds = permissionService.getRoleMenuListByRoleId(role.getId());
                roleMenuIds = CollUtil.intersectionDistinct(roleMenuIds, menuIds);
                permissionService.assignRoleMenu(role.getId(), roleMenuIds);
                log.info("[updateTenantRoleMenu][角色({}/{}) 的权限修改为({})]", role.getId(), role.getTenantId(), roleMenuIds);
            });
        });
    }

    @Override
    public void deleteTenant(Long id) {
        // 校验存在
        validateUpdateTenant(id);
        // 删除
        tenantMapper.deleteById(id);
        if (tenantFrameworkService != null) {
            tenantFrameworkService.invalidate(id);
        }
        applicationEventPublisher.publishEvent(new cn.iocoder.yudao.module.system.api.tenant.TenantDeletedEvent(id));
    }

    @Override
    public void deleteTenantList(List<Long> ids) {
        // 1. 校验存在
        ids.forEach(this::validateUpdateTenant);

        // 2. 批量删除
        tenantMapper.deleteByIds(ids);
        if (tenantFrameworkService != null) {
            tenantFrameworkService.invalidate(null);
        }
        ids.forEach(id -> applicationEventPublisher.publishEvent(
                new cn.iocoder.yudao.module.system.api.tenant.TenantDeletedEvent(id)));
    }

    private TenantDO validateUpdateTenant(Long id) {
        // 进入客户后台时只能改当前这家，避免带别家编号越权操作
        cn.iocoder.yudao.framework.tenant.core.util.TenantVisitUtils.assertInVisitScope(id);
        TenantDO tenant = tenantMapper.selectById(id);
        if (tenant == null) {
            throw exception(TENANT_NOT_EXISTS);
        }
        // 内置租户，不允许删除
        if (isSystemTenant(tenant)) {
            throw exception(TENANT_CAN_NOT_UPDATE_SYSTEM);
        }
        return tenant;
    }

    @Override
    public TenantDO getTenant(Long id) {
        return tenantMapper.selectById(id);
    }

    @Override
    public PageResult<TenantDO> getTenantPage(TenantPageReqVO pageReqVO) {
        return tenantMapper.selectPage(pageReqVO);
    }

    @Override
    public TenantDO getTenantByName(String name) {
        return tenantMapper.selectByName(name);
    }

    @Override
    public TenantDO getTenantByWebsite(String website) {
        List<TenantDO> tenants = tenantMapper.selectListByWebsite(website);
        return CollUtil.getFirst(tenants);
    }

    @Override
    public Long getTenantCountByPackageId(Long packageId) {
        return tenantMapper.selectCountByPackageId(packageId);
    }

    @Override
    public List<TenantDO> getTenantListByPackageId(Long packageId) {
        return tenantMapper.selectListByPackageId(packageId);
    }

    @Override
    public List<TenantDO> getTenantListByStatus(Integer status) {
        return tenantMapper.selectListByStatus(status);
    }

    @Override
    public void handleTenantInfo(TenantInfoHandler handler) {
        // 如果禁用，则不执行逻辑
        if (isTenantDisable()) {
            return;
        }
        // 获得租户
        TenantDO tenant = getTenant(TenantContextHolder.getRequiredTenantId());
        // 执行处理器
        handler.handle(tenant);
    }

    @Override
    public void handleTenantMenu(TenantMenuHandler handler) {
        // 如果禁用，则不执行逻辑
        if (isTenantDisable()) {
            return;
        }
        // 获得租户，然后获得菜单
        TenantDO tenant = getTenant(TenantContextHolder.getRequiredTenantId());
        Set<Long> menuIds;
        if (isSystemTenant(tenant)) { // 系统租户，菜单是全量的
            menuIds = CollectionUtils.convertSet(menuService.getMenuList(), MenuDO::getId);
        } else {
            menuIds = tenantPackageService.getTenantPackage(tenant.getPackageId()).getMenuIds();
        }
        // 执行处理器
        handler.handle(menuIds);
    }

    private static boolean isSystemTenant(TenantDO tenant) {
        return Objects.equals(tenant.getPackageId(), TenantDO.PACKAGE_ID_SYSTEM);
    }

    private boolean isTenantDisable() {
        return tenantProperties == null || Boolean.FALSE.equals(tenantProperties.getEnable());
    }

}
