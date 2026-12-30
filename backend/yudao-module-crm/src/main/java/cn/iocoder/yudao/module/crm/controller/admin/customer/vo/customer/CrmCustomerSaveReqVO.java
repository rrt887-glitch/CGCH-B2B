package cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer;

import cn.iocoder.yudao.framework.common.validation.InEnum;
import java.util.List;
import cn.iocoder.yudao.framework.excel.core.annotations.DictFormat;
import cn.iocoder.yudao.module.crm.enums.customer.CrmCustomerLevelEnum;
import cn.iocoder.yudao.module.crm.framework.operatelog.core.CrmCustomerIndustryParseFunction;
import cn.iocoder.yudao.module.crm.framework.operatelog.core.CrmCustomerLevelParseFunction;
import cn.iocoder.yudao.module.crm.framework.operatelog.core.CrmCustomerSourceParseFunction;
import cn.iocoder.yudao.module.crm.framework.operatelog.core.SysAreaParseFunction;
import com.mzt.logapi.starter.annotation.DiffLogField;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;

import static cn.iocoder.yudao.framework.common.util.date.DateUtils.FORMAT_YEAR_MONTH_DAY_HOUR_MINUTE_SECOND;
import static cn.iocoder.yudao.module.crm.enums.DictTypeConstants.CRM_CUSTOMER_INDUSTRY;

@Schema(description = "管理后台 - CRM 客户新增/修改 Request VO")
@Data
public class CrmCustomerSaveReqVO {

    @Schema(description = "编号", requiredMode = Schema.RequiredMode.REQUIRED, example = "13563")
    private Long id;

    @Schema(description = "客户名称", requiredMode = Schema.RequiredMode.REQUIRED, example = "赵六")
    @DiffLogField(name = "客户名称")
    @NotBlank(message = "客户名称不能为空")
    private String name;

    @Schema(description = "下次联系时间")
    @DiffLogField(name = "下次联系时间")
    @DateTimeFormat(pattern = FORMAT_YEAR_MONTH_DAY_HOUR_MINUTE_SECOND)
    private LocalDateTime contactNextTime;

    @Schema(description = "负责人的用户编号", requiredMode = Schema.RequiredMode.REQUIRED, example = "13563")
    @NotNull(message = "负责人的用户编号不能为空")
    private Long ownerUserId;

    @Schema(description = "手机", example = "18000000000")
    @DiffLogField(name = "手机")
    @Pattern(regexp = "^$|^\\+?[\\d\\s().-]{6,32}$", message = "手机号格式不正确")
    private String mobile;

    @Schema(description = "电话", example = "18000000000")
    @DiffLogField(name = "电话")
    @Pattern(regexp = "^$|^\\+?[\\d\\s().-]{6,32}$", message = "电话格式不正确")
    private String telephone;

    @Schema(description = "QQ", example = "123456789")
    @DiffLogField(name = "QQ")
    @Size(max = 20, message = "QQ长度不能超过 20 个字符")
    private String qq;

    @Schema(description = "微信", example = "123456789")
    @DiffLogField(name = "微信")
    @Size(max = 255, message = "微信长度不能超过 255 个字符")
    private String wechat;

    @Schema(description = "邮箱", example = "123456789@qq.com")
    @DiffLogField(name = "邮箱")
    @Email(message = "邮箱格式不正确")
    @Size(max = 255, message = "邮箱长度不能超过 255 个字符")
    private String email;

    @Schema(description = "地区编号", example = "20158")
    @DiffLogField(name = "地区编号", function = SysAreaParseFunction.NAME)
    private Integer areaId;

    @Schema(description = "详细地址", example = "北京市海淀区")
    @DiffLogField(name = "详细地址")
    private String detailAddress;

    @Schema(description = "所属行业", example = "1")
    @DiffLogField(name = "所属行业", function = CrmCustomerIndustryParseFunction.NAME)
    @DictFormat(CRM_CUSTOMER_INDUSTRY)
    private Integer industryId;

    @Schema(description = "客户等级", example = "2")
    @DiffLogField(name = "客户等级", function = CrmCustomerLevelParseFunction.NAME)
    @InEnum(CrmCustomerLevelEnum.class)
    private Integer level;

    @Schema(description = "客户来源", example = "3")
    @DiffLogField(name = "客户来源", function = CrmCustomerSourceParseFunction.NAME)
    private Integer source;

    @Schema(description = "备注", example = "随便")
    @DiffLogField(name = "备注")
    private String remark;


    // ========== CGCH 外贸字段 ==========

    @Schema(description = "国家/地区，ISO 3166-1 二字码", example = "US")
    private String countryCode;

    @Schema(description = "公司名称", example = "Acme Inc.")
    private String companyName;

    @Schema(description = "公司官网", example = "https://acme.example")
    private String website;

    @Schema(description = "WhatsApp 号码，含国际区号", example = "+14155550100")
    private String whatsapp;

    @Schema(description = "需求产品", example = "激光生发帽 T1")
    @DiffLogField(name = "需求产品")
    @Size(max = 255, message = "需求产品长度不能超过 255 个字符")
    private String demandProduct;

    @Schema(description = "需求产品编号列表（关联 crm_demand_product）", example = "[1, 2]")
    private List<Long> demandProductIds;

    @Schema(description = "表单来源", example = "2026广交会表单")
    @DiffLogField(name = "表单来源")
    @Size(max = 128, message = "表单来源长度不能超过 128 个字符")
    private String formSource;

    @Schema(description = "客户分组编号", example = "1")
    private Long groupId;

    @Schema(description = "标签编号列表", example = "[1, 2]")
    private List<Long> tagIds;

    @Schema(description = "客户性质编号（单选，关联 crm_customer_nature）", example = "1")
    private Long natureId;

    @Schema(description = "是否由 AI 数字员工托管接待", example = "true")
    private Boolean aiHosted;

    @Schema(description = "创建日期（新建补录历史客户时可选填，不填则默认当前时间）")
    @DateTimeFormat(pattern = FORMAT_YEAR_MONTH_DAY_HOUR_MINUTE_SECOND)
    private LocalDateTime createTime;

    /** 反序列化时自动清洗 p:+52... / tel: 等常见外贸导出前缀，避免 @Pattern 拦截合法国际号码 */
    public CrmCustomerSaveReqVO setMobile(String mobile) {
        this.mobile = cn.iocoder.yudao.module.crm.service.customer.CrmCustomerServiceImpl.cleanPhoneText(mobile);
        return this;
    }

    public CrmCustomerSaveReqVO setTelephone(String telephone) {
        this.telephone = cn.iocoder.yudao.module.crm.service.customer.CrmCustomerServiceImpl.cleanPhoneText(telephone);
        return this;
    }

}
