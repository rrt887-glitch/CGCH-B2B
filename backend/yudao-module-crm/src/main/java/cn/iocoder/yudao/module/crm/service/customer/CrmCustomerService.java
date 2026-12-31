package cn.iocoder.yudao.module.crm.service.customer;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.*;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.service.customer.bo.CrmCustomerCreateReqBO;
import jakarta.validation.Valid;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.convertMap;

/**
 * 客户 Service 接口
 *
 * @author Wanwan
 */
public interface CrmCustomerService {

    /**
     * 创建客户
     *
     * @param createReqVO 创建信息
     * @param userId      用户编号
     * @return 编号
     */
    Long createCustomer(@Valid CrmCustomerSaveReqVO createReqVO, Long userId);

    /**
     * 更新客户
     *
     * @param updateReqVO 更新信息
     */
    void updateCustomer(@Valid CrmCustomerSaveReqVO updateReqVO);

    /**
     * 更新客户的跟进状态
     *
     * @param id         编号
     * @param dealStatus 跟进状态
     */
    void updateCustomerDealStatus(Long id, Boolean dealStatus);

    /**
     * 设置 / 取消特别关注
     */
    void updateCustomerStarred(Long id, Boolean starred);

    /** 校验当前用户能查看这个客户（CRM 数据权限 READ），返回客户；供其他模块（例如沟通记录）使用 */
    CrmCustomerDO validateCustomerReadable(Long id);

    /** 修改客户的标签和分组；groupId 为空表示不分组 */
    void updateCustomerTags(Long id, java.util.List<Long> tagIds, Long groupId);

    /** 修改客户阶段，并记一条跟进记录「客户阶段：A → B」 */
    void updateCustomerStage(Long id, Integer stage);

    /** 各阶段的客户数（按数据权限：我负责的 + 下属负责的） */
    java.util.Map<Integer, Long> getStageStats(Long userId, String keyword);

    /**
     * 客户工作台 - 管道统计（scope / filtered / facets / scopeOptions）
     *
     * @param reqVO  复用分页查询的筛选字段（pageNo/pageSize/stage/archived 忽略）
     * @param userId 当前登录用户编号
     * @return 统计结果
     */
    CrmCustomerPipelineStatsRespVO getPipelineStats(CrmCustomerPageReqVO reqVO, Long userId);

    /**
     * 客户查重提示：与新建/导入保存时的查重口径一致（当前租户全库，含公海与其他同事负责的客户），
     * 复用 {@link #findDuplicateCustomerByName(String, String)} 与
     * {@link #findDuplicateCustomerByContact(String, String...)} 的判定，最多返回 3 条，只做提示不阻断保存。
     * 无权限查看的命中由 Controller 统一脱敏，本方法返回的 DO 仅供内部使用。
     *
     * @param reqVO  查重条件
     * @param userId 当前登录用户编号（接口兼容保留；脱敏在 Controller 按当前登录人处理）
     * @return 命中的客户列表（最多 3 条）
     */
    List<CrmCustomerDO> checkDuplicateCustomers(CrmCustomerDuplicateCheckReqVO reqVO, Long userId);

    /**
     * 更新客户相关的跟进信息
     *
     * @param id                 编号
     * @param contactNextTime    下次联系时间
     * @param contactLastContent 最后联系内容
     */
    void updateCustomerFollowUp(Long id, LocalDateTime contactNextTime, String contactLastContent);

    /**
     * 删除客户
     *
     * @param id 编号
     */
    void deleteCustomer(Long id);

    /**
     * 获得客户
     *
     * @param id 编号
     * @return 客户
     */
    CrmCustomerDO getCustomer(Long id);

    /**
     * 获得客户列表
     *
     * @param ids 客户编号数组
     * @return 客户列表
     * @author ljlleo
     */
    List<CrmCustomerDO> getCustomerList(Collection<Long> ids);

    /**
     * 获得客户 Map
     *
     * @param ids 客户编号数组
     * @return 客户 Map
     */
    default Map<Long, CrmCustomerDO> getCustomerMap(Collection<Long> ids) {
        return convertMap(getCustomerList(ids), CrmCustomerDO::getId);
    }

    /**
     * 获得客户分页
     *
     * @param pageReqVO 分页查询
     * @param userId    用户编号
     * @return 客户分页
     */
    PageResult<CrmCustomerDO> getCustomerPage(CrmCustomerPageReqVO pageReqVO, Long userId);

    /**
     * 获得放入公海提醒的客户分页
     *
     * @param pageVO 分页查询
     * @param userId 用户编号
     * @return 客户分页
     */
    PageResult<CrmCustomerDO> getPutPoolRemindCustomerPage(CrmCustomerPageReqVO pageVO, Long userId);

    /**
     * 获得待进入公海的客户数量
     *
     * @param userId 用户编号
     * @return 提醒数量
     */
    Long getPutPoolRemindCustomerCount(Long userId);

    /**
     * 获得今日需联系客户数量
     *
     * @param userId 用户编号
     * @return 提醒数量
     */
    Long getTodayContactCustomerCount(Long userId);

    /**
     * 获得分配给我的客户数量
     *
     * @param userId 用户编号
     * @return 提醒数量
     */
    Long getFollowCustomerCount(Long userId);

    /**
     * 校验客户是否存在
     *
     * @param id 编号
     */
    void validateCustomer(Long id);

    /**
     * 客户转移
     *
     * @param reqVO  请求
     * @param userId 用户编号
     */
    void transferCustomer(CrmCustomerTransferReqVO reqVO, Long userId);

    /**
     * 锁定/解锁客户
     *
     * @param lockReqVO 更新信息
     * @param userId    用户编号
     */
    void lockCustomer(@Valid CrmCustomerLockReqVO lockReqVO, Long userId);

    /**
     * 创建客户
     *
     * @param customerCreateReq 请求信息
     * @param userId            用户编号
     * @return 客户列表
     */
    Long createCustomer(CrmCustomerCreateReqBO customerCreateReq, Long userId);

    /**
     * 批量导入客户
     *
     * @param importCustomers 导入客户列表
     * @param importReqVO     请求
     * @return 导入结果
     */
    CrmCustomerImportRespVO importCustomerList(List<CrmCustomerImportExcelVO> importCustomers, CrmCustomerImportReqVO importReqVO);

    /**
     * 按联系方式（邮箱或任意电话/WhatsApp 号码）在当前租户全部客户（含公海）中查找已有客户，用于进线自动建档与线索转客户去重
     *
     * @param email  邮箱（可为空）
     * @param phones 电话/手机/WhatsApp（可为空）
     * @return 命中的已有客户，未命中返回 null
     */
    CrmCustomerDO findDuplicateCustomerByContact(String email, String... phones);

    /**
     * 按客户名称（+ 公司规则）在当前租户全部客户（含公海）中查找已有客户，用于线索转客户兜底去重
     *
     * 规则与新建/导入一致：名称标准化后相等，且不属于「双方公司名都填写且不同」
     *
     * @param name        客户名称
     * @param companyName 公司名称（可为空）
     * @return 命中的已有客户，未命中返回 null
     */
    CrmCustomerDO findDuplicateCustomerByName(String name, String companyName);

    // ==================== 公海相关操作 ====================

    /**
     * 客户放入公海
     *
     * @param id 客户编号
     */
    void putCustomerPool(Long id);

    /**
     * 领取公海客户
     *
     * @param ids         要领取的客户编号数组
     * @param ownerUserId 负责人
     * @param isReceive   是/否领取；true - 领取；false - 分配
     */
    void receiveCustomer(List<Long> ids, Long ownerUserId, Boolean isReceive);

    /**
     * 【系统】客户自动掉入公海
     *
     * @return 掉入公海数量
     */
    int autoPutCustomerPool();

}
