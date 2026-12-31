package cn.iocoder.yudao.module.channel.service.whatsapp;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo.ChannelWaNumberVerifyRespVO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaAccountDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationDO;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaAccountMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaConversationMapper;
import cn.iocoder.yudao.module.channel.service.evolution.ChannelEvolutionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.WA_ACCOUNT_DISABLED;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.WA_NEW_CHAT_ONLY_WHATSAPP;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.WA_PHONE_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 号码注册状态校验状态机：existing 优先、官方 unsupported、Evolution 未启用/离线/缓存/Provider 结果与异常，
 * 以及 verify 接口的号码规整与参数校验。缓存 TTL：registered 10 分钟、unregistered 5 分钟；unknown 不缓存。
 */
@ExtendWith(MockitoExtension.class)
class ChannelWaNumberVerifyTest {

    private static final Long USER_ID = 7L;
    private static final Long ACCOUNT_ID = 42L;
    private static final String DIGITS = "8618675095407";
    private static final String KEY = "cgch:wa:number-check:1:42:" + DIGITS;

    @Mock
    private ChannelWaAccountMapper accountMapper;
    @Mock
    private ChannelWaConversationMapper conversationMapper;
    @Mock
    private ChannelEvolutionService evolutionService;
    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    @InjectMocks
    private ChannelWhatsAppService service;

    private ChannelWaAccountDO account;

    @BeforeEach
    void setUp() {
        account = ChannelWaAccountDO.builder().id(ACCOUNT_ID).userId(USER_ID)
                .platform(ChannelWaAccountDO.PLATFORM_WHATSAPP).authType(ChannelWaAccountDO.AUTH_EVOLUTION)
                .phoneNumberId("cgch-instance").connState(ChannelWaAccountDO.CONN_OPEN).enabled(true).build();
        account.setTenantId(1L);
        when(accountMapper.selectById(ACCOUNT_ID)).thenReturn(account);
        // 部分状态（existing / 官方 / 离线）不会走到 Redis，统一用 lenient 避免多余 stub 报错
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    void 已有会话直接返回existing_不查Evolution也不缓存() {
        ChannelWaConversationDO existing = ChannelWaConversationDO.builder()
                .id(99L).accountId(ACCOUNT_ID).waId(DIGITS).build();
        when(conversationMapper.selectByAccountIdAndWaId(ACCOUNT_ID, DIGITS)).thenReturn(existing);

        ChannelWaNumberVerifyRespVO r = service.verifyNumber(USER_ID, ACCOUNT_ID, "+86 186-7509-5407");

        assertEquals("existing", r.getStatus());
        assertEquals(99L, r.getExistingConversationId());
        assertEquals("+8618675095407", r.getNormalizedPhone());
        assertEquals(ACCOUNT_ID, r.getAccountId());
        assertNull(r.getReason());
        verifyNoInteractions(evolutionService);
        verify(valueOperations, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void 官方账号返回unsupported_不调用Evolution() {
        account.setAuthType(ChannelWaAccountDO.AUTH_MANUAL);

        ChannelWaNumberVerifyRespVO r = service.verifyNumber(USER_ID, ACCOUNT_ID, DIGITS);

        assertEquals("unsupported", r.getStatus());
        assertEquals("CLOUD_NO_PRECHECK", r.getReason());
        assertNull(r.getExistingConversationId());
        assertEquals("+8618675095407", r.getNormalizedPhone());
        verifyNoInteractions(evolutionService);
    }

    @Test
    void Evolution未启用返回unknown_SERVICE_DISABLED() {
        when(evolutionService.enabled()).thenReturn(false);

        ChannelWaNumberVerifyRespVO r = service.verifyNumber(USER_ID, ACCOUNT_ID, DIGITS);

        assertEquals("unknown", r.getStatus());
        assertEquals("SERVICE_DISABLED", r.getReason());
        verify(evolutionService, never()).checkNumber(any(), anyString());
    }

    @Test
    void 账号离线返回unknown_ACCOUNT_OFFLINE() {
        account.setConnState(ChannelWaAccountDO.CONN_CLOSE);
        when(evolutionService.enabled()).thenReturn(true);

        ChannelWaNumberVerifyRespVO r = service.verifyNumber(USER_ID, ACCOUNT_ID, DIGITS);

        assertEquals("unknown", r.getStatus());
        assertEquals("ACCOUNT_OFFLINE", r.getReason());
        verify(evolutionService, never()).checkNumber(any(), anyString());
    }

    @Test
    void 命中注册缓存直接返回_不重复调用Evolution() {
        when(evolutionService.enabled()).thenReturn(true);
        when(valueOperations.get(KEY)).thenReturn("registered");

        ChannelWaNumberVerifyRespVO r = service.verifyNumber(USER_ID, ACCOUNT_ID, DIGITS);

        assertEquals("registered", r.getStatus());
        verify(evolutionService, never()).checkNumber(any(), anyString());
    }

    @Test
    void 命中未注册缓存直接返回_不重复调用Evolution() {
        when(evolutionService.enabled()).thenReturn(true);
        when(valueOperations.get(KEY)).thenReturn("unregistered");

        ChannelWaNumberVerifyRespVO r = service.verifyNumber(USER_ID, ACCOUNT_ID, DIGITS);

        assertEquals("unregistered", r.getStatus());
        verify(evolutionService, never()).checkNumber(any(), anyString());
    }

    @Test
    void Provider返回true_注册成功并缓存10分钟() {
        when(evolutionService.enabled()).thenReturn(true);
        when(evolutionService.checkNumber(account, DIGITS)).thenReturn(true);

        ChannelWaNumberVerifyRespVO r = service.verifyNumber(USER_ID, ACCOUNT_ID, DIGITS);

        assertEquals("registered", r.getStatus());
        verify(valueOperations).set(KEY, "registered", Duration.ofSeconds(600));
    }

    @Test
    void Provider返回false_未注册并缓存5分钟() {
        when(evolutionService.enabled()).thenReturn(true);
        when(evolutionService.checkNumber(account, DIGITS)).thenReturn(false);

        ChannelWaNumberVerifyRespVO r = service.verifyNumber(USER_ID, ACCOUNT_ID, DIGITS);

        assertEquals("unregistered", r.getStatus());
        verify(valueOperations).set(KEY, "unregistered", Duration.ofSeconds(300));
    }

    @Test
    void Provider返回null_按无法验证处理且不缓存() {
        when(evolutionService.enabled()).thenReturn(true);
        when(evolutionService.checkNumber(account, DIGITS)).thenReturn(null);

        ChannelWaNumberVerifyRespVO r = service.verifyNumber(USER_ID, ACCOUNT_ID, DIGITS);

        assertEquals("unknown", r.getStatus());
        assertEquals("PROVIDER_ERROR", r.getReason());
        verify(valueOperations, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void Provider异常_按无法验证处理且不缓存_不泄漏原始信息() {
        when(evolutionService.enabled()).thenReturn(true);
        when(evolutionService.checkNumber(account, DIGITS))
                .thenThrow(new WaGraphClient.WaApiException("secret raw provider message HTTP 500"));

        ChannelWaNumberVerifyRespVO r = service.verifyNumber(USER_ID, ACCOUNT_ID, DIGITS);

        assertEquals("unknown", r.getStatus());
        assertEquals("PROVIDER_ERROR", r.getReason());
        assertFalse(String.valueOf(r.getReason()).contains("secret"));
        verify(valueOperations, never()).set(anyString(), anyString(), any(Duration.class));
    }

    @Test
    void Redis读写异常不阻塞主流程() {
        when(evolutionService.enabled()).thenReturn(true);
        when(valueOperations.get(KEY)).thenThrow(new IllegalStateException("redis down"));
        when(evolutionService.checkNumber(account, DIGITS)).thenReturn(true);
        org.mockito.Mockito.doThrow(new IllegalStateException("redis down"))
                .when(valueOperations).set(anyString(), anyString(), any(Duration.class));

        ChannelWaNumberVerifyRespVO r = service.verifyNumber(USER_ID, ACCOUNT_ID, DIGITS);

        assertEquals("registered", r.getStatus());
    }

    @Test
    void 号码非法抛WA_PHONE_INVALID_非WhatsApp账号抛仅支持WhatsApp() {
        ServiceException invalid = assertThrows(ServiceException.class,
                () -> service.verifyNumber(USER_ID, ACCOUNT_ID, "12345"));
        assertEquals(WA_PHONE_INVALID.getCode(), invalid.getCode());

        account.setPlatform(ChannelWaAccountDO.PLATFORM_MESSENGER);
        ServiceException notWa = assertThrows(ServiceException.class,
                () -> service.verifyNumber(USER_ID, ACCOUNT_ID, DIGITS));
        assertEquals(WA_NEW_CHAT_ONLY_WHATSAPP.getCode(), notWa.getCode());
        verifyNoInteractions(evolutionService);
    }

    @Test
    void 停用账号verify被拒_不调用Evolution() {
        account.setEnabled(false);

        ServiceException ex = assertThrows(ServiceException.class,
                () -> service.verifyNumber(USER_ID, ACCOUNT_ID, DIGITS));

        assertEquals(WA_ACCOUNT_DISABLED.getCode(), ex.getCode());
        verifyNoInteractions(evolutionService);
    }

    @Test
    void enabled为空的历史账号按启用处理_verify正常返回() {
        account.setEnabled(null);
        account.setAuthType(ChannelWaAccountDO.AUTH_MANUAL);

        ChannelWaNumberVerifyRespVO r = service.verifyNumber(USER_ID, ACCOUNT_ID, DIGITS);

        assertEquals("unsupported", r.getStatus());
        verifyNoInteractions(evolutionService);
    }
}
