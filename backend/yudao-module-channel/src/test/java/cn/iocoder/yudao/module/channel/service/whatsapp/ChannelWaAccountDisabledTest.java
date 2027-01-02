package cn.iocoder.yudao.module.channel.service.whatsapp;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo.ChannelWaGroupCreateReqVO;
import cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo.ChannelWaMessageRespVO;
import cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo.ChannelWaSendReqVO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaAccountDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaMessageDO;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaAccountMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaConversationMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaMessageMapper;
import cn.iocoder.yudao.module.channel.service.evolution.ChannelEvolutionService;
import cn.iocoder.yudao.module.channel.service.policy.ChannelSendPolicyService;
import cn.iocoder.yudao.module.channel.service.realtime.ChannelRealtimeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;

import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.WA_ACCOUNT_DISABLED;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.WA_PHONE_IS_OWN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 停用的号码（enabled=false）不允许再预检 / 发起新对话 / 发送（含已打开会话、AI / 系统发送、模板、媒体、建群）；
 * enabled 为空的历史数据按启用处理；只读入口走的 validateAccount 仍可正常读取历史数据。
 */
@ExtendWith(MockitoExtension.class)
class ChannelWaAccountDisabledTest {

    private static final Long USER_ID = 7L;
    private static final Long ACCOUNT_ID = 42L;
    private static final Long CONVERSATION_ID = 99L;
    private static final String DIGITS = "8618675095407";

    @Mock
    private ChannelWaAccountMapper accountMapper;
    @Mock
    private ChannelWaConversationMapper conversationMapper;
    @Mock
    private ChannelWaMessageMapper messageMapper;
    @Mock
    private ChannelEvolutionService evolutionService;
    @Mock
    private ChannelSendPolicyService channelSendPolicyService;
    @Mock
    private ChannelRealtimeService channelRealtimeService;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    @InjectMocks
    private ChannelWhatsAppService service;

    private ChannelWaAccountDO account;

    @BeforeEach
    void setUp() {
        account = ChannelWaAccountDO.builder().id(ACCOUNT_ID).userId(USER_ID)
                .platform(ChannelWaAccountDO.PLATFORM_WHATSAPP).authType(ChannelWaAccountDO.AUTH_EVOLUTION)
                .phoneNumberId("cgch-instance").connState(ChannelWaAccountDO.CONN_OPEN).enabled(false).build();
        account.setTenantId(1L);
        when(accountMapper.selectById(ACCOUNT_ID)).thenReturn(account);
    }

    private static ChannelWaConversationDO conversation() {
        return ChannelWaConversationDO.builder().id(CONVERSATION_ID).accountId(ACCOUNT_ID)
                .waId(DIGITS).ownerUserId(USER_ID).platform(ChannelWaAccountDO.PLATFORM_WHATSAPP)
                .lastInboundTime(LocalDateTime.now()).build();
    }

    private static ChannelWaSendReqVO sendReqByConversation() {
        return new ChannelWaSendReqVO().setConversationId(CONVERSATION_ID).setText("hello");
    }

    @Test
    void 停用账号createConversation被拒_不预检不建会话() {
        ServiceException ex = assertThrows(ServiceException.class,
                () -> service.createConversation(USER_ID, ACCOUNT_ID, "+86 186 7509 5407"));

        assertEquals(WA_ACCOUNT_DISABLED.getCode(), ex.getCode());
        verifyNoInteractions(conversationMapper, evolutionService);
    }

    @Test
    void 停用账号send按accountId被拒_不预检不发送() {
        ChannelWaSendReqVO req = new ChannelWaSendReqVO().setAccountId(ACCOUNT_ID)
                .setTo("+86 186 7509 5407").setText("hello");

        ServiceException ex = assertThrows(ServiceException.class, () -> service.send(USER_ID, req));

        assertEquals(WA_ACCOUNT_DISABLED.getCode(), ex.getCode());
        verifyNoInteractions(conversationMapper, messageMapper, evolutionService);
    }

    @Test
    void 按accountId给本公司自有号码发送时被拒_不建会话() {
        ChannelWaAccountDO enabled = ChannelWaAccountDO.builder().id(ACCOUNT_ID).userId(USER_ID)
                .platform(ChannelWaAccountDO.PLATFORM_WHATSAPP).authType(ChannelWaAccountDO.AUTH_EVOLUTION)
                .phoneNumberId("cgch-instance").displayPhone("+86 186 7509 5407").enabled(true).build();
        enabled.setTenantId(1L);
        when(accountMapper.selectById(ACCOUNT_ID)).thenReturn(enabled);
        when(accountMapper.selectList()).thenReturn(List.of(enabled));
        ChannelWaSendReqVO req = new ChannelWaSendReqVO().setAccountId(ACCOUNT_ID)
                .setTo("+86 186 7509 5407").setText("hello");

        ServiceException ex = assertThrows(ServiceException.class, () -> service.send(USER_ID, req));

        assertEquals(WA_PHONE_IS_OWN.getCode(), ex.getCode());
        verifyNoInteractions(conversationMapper, messageMapper, evolutionService);
    }

    @Test
    void 停用账号send按conversationId被拒_已打开会话也不能再发() {
        when(conversationMapper.selectById(CONVERSATION_ID)).thenReturn(conversation());

        ServiceException ex = assertThrows(ServiceException.class,
                () -> service.send(USER_ID, sendReqByConversation()));

        assertEquals(WA_ACCOUNT_DISABLED.getCode(), ex.getCode());
        verifyNoInteractions(messageMapper, evolutionService);
    }

    @Test
    void 停用账号AI发送同样被拒() {
        when(conversationMapper.selectById(CONVERSATION_ID)).thenReturn(conversation());

        ServiceException ex = assertThrows(ServiceException.class,
                () -> service.send(USER_ID, sendReqByConversation(), true));

        assertEquals(WA_ACCOUNT_DISABLED.getCode(), ex.getCode());
        verifyNoInteractions(messageMapper, evolutionService);
    }

    @Test
    void 停用账号模板发送被拒() {
        when(conversationMapper.selectById(CONVERSATION_ID)).thenReturn(conversation());
        ChannelWaSendReqVO req = new ChannelWaSendReqVO().setConversationId(CONVERSATION_ID)
                .setTemplateName("hello_world").setTemplateLanguage("en_US");

        ServiceException ex = assertThrows(ServiceException.class, () -> service.send(USER_ID, req));

        assertEquals(WA_ACCOUNT_DISABLED.getCode(), ex.getCode());
        verifyNoInteractions(messageMapper, evolutionService);
    }

    @Test
    void 停用账号sendMedia被拒() {
        when(conversationMapper.selectById(CONVERSATION_ID)).thenReturn(conversation());
        MockMultipartFile file = new MockMultipartFile("file", "a.txt", "text/plain",
                "hello".getBytes(StandardCharsets.UTF_8));

        ServiceException ex = assertThrows(ServiceException.class,
                () -> service.sendMedia(USER_ID, CONVERSATION_ID, file, null));

        assertEquals(WA_ACCOUNT_DISABLED.getCode(), ex.getCode());
        verifyNoInteractions(messageMapper, evolutionService);
    }

    @Test
    void 停用账号createGroup被拒_不调用Evolution建群() {
        ChannelWaGroupCreateReqVO req = new ChannelWaGroupCreateReqVO().setAccountId(ACCOUNT_ID)
                .setSubject("test").setParticipants(List.of(DIGITS));

        ServiceException ex = assertThrows(ServiceException.class, () -> service.createGroup(USER_ID, req));

        assertEquals(WA_ACCOUNT_DISABLED.getCode(), ex.getCode());
        verifyNoInteractions(evolutionService, conversationMapper);
    }

    @Test
    void 停用账号仍可通过validateAccount读取_只读入口不受影响() {
        assertSame(account, service.validateAccount(USER_ID, ACCOUNT_ID));
    }

    @Test
    void enabled为空的历史账号按启用处理_createConversation不受影响() {
        account.setEnabled(null);
        ChannelWaConversationDO conv = ChannelWaConversationDO.builder().id(CONVERSATION_ID)
                .accountId(ACCOUNT_ID).waId(DIGITS).lastMessageTime(LocalDateTime.now()).build();
        when(conversationMapper.selectByAccountIdAndWaId(ACCOUNT_ID, DIGITS)).thenReturn(conv);

        assertEquals(CONVERSATION_ID, service.createConversation(USER_ID, ACCOUNT_ID, DIGITS));
        verifyNoInteractions(evolutionService);
    }

    @Test
    void enabled为空的历史账号按启用处理_send不受影响() {
        account.setEnabled(null);
        account.setPlatform(ChannelWaAccountDO.PLATFORM_WEB);
        account.setAuthType(ChannelWaAccountDO.AUTH_MANUAL);
        ChannelWaConversationDO conv = ChannelWaConversationDO.builder().id(CONVERSATION_ID).accountId(ACCOUNT_ID)
                .waId(DIGITS).ownerUserId(USER_ID).platform(ChannelWaAccountDO.PLATFORM_WEB).build();
        when(conversationMapper.selectById(CONVERSATION_ID)).thenReturn(conv);

        ChannelWaMessageRespVO resp = service.send(USER_ID, sendReqByConversation());

        assertTrue(resp.getWaMessageId().startsWith("webout_"));
        verify(messageMapper).insert(any(ChannelWaMessageDO.class));
    }
}
