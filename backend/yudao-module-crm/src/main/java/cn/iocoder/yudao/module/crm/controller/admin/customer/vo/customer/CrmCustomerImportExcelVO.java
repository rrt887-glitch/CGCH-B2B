package cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer;

import cn.idev.excel.annotation.ExcelProperty;
import cn.iocoder.yudao.framework.excel.core.annotations.DictFormat;
import cn.iocoder.yudao.framework.excel.core.annotations.ExcelColumnSelect;
import cn.iocoder.yudao.framework.excel.core.convert.AreaConvert;
import cn.iocoder.yudao.framework.excel.core.convert.DictConvert;
import cn.iocoder.yudao.module.crm.framework.excel.core.AreaExcelColumnSelectFunction;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import static cn.iocoder.yudao.module.crm.enums.DictTypeConstants.*;

/**
 * 客户 Excel 标准导入 / 导出 / 模板 VO（严格对齐 20 列标准表头）
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class CrmCustomerImportExcelVO {

    @ExcelProperty("客户名称")
    private String name;

    @ExcelProperty("手机")
    private String mobile;

    @ExcelProperty("电话")
    private String telephone;

    @ExcelProperty("QQ")
    private String qq;

    @ExcelProperty("微信")
    private String wechat;

    @ExcelProperty("邮箱")
    private String email;

    @ExcelProperty(value = "地区", converter = AreaConvert.class)
    @ExcelColumnSelect(functionName = AreaExcelColumnSelectFunction.NAME)
    private Integer areaId;

    @ExcelProperty("详细地址")
    private String detailAddress;

    @ExcelProperty(value = "所属行业", converter = DictConvert.class)
    @DictFormat(CRM_CUSTOMER_INDUSTRY)
    @ExcelColumnSelect(dictType = CRM_CUSTOMER_INDUSTRY)
    private Integer industryId;

    @ExcelProperty(value = "客户等级", converter = DictConvert.class)
    @DictFormat(CRM_CUSTOMER_LEVEL)
    @ExcelColumnSelect(dictType = CRM_CUSTOMER_LEVEL)
    private Integer level;

    @ExcelProperty(value = "客户来源", converter = DictConvert.class)
    @DictFormat(CRM_CUSTOMER_SOURCE)
    @ExcelColumnSelect(dictType = CRM_CUSTOMER_SOURCE)
    private Integer source;

    @ExcelProperty("需求产品")
    private String demandProduct;

    @ExcelProperty("负责人")
    private String ownerUserName;

    @ExcelProperty("备注")
    private String remark;

    @ExcelProperty("跟进情况")
    private String contactLastContent;

    @ExcelProperty("表单来源")
    private String formSource;

    @ExcelProperty("公司名称")
    private String companyName;

    @ExcelProperty("国家/地区（二字码，如 US）")
    private String countryCode;

    @ExcelProperty("公司官网")
    private String website;

    @ExcelProperty("WhatsApp")
    private String whatsapp;

    @ExcelProperty("客户标签")
    private String tagNames;

    @ExcelProperty("客户性质")
    private String natureName;

}
