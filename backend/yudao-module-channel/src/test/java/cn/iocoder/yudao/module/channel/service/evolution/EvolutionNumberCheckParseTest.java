package cn.iocoder.yudao.module.channel.service.evolution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Evolution 号码注册状态查询（POST /chat/whatsappNumbers/{instance}）响应解析：
 * 只有明确匹配到该号码且 exists 是布尔值时才可信；缺项 / 非布尔 / 畸形 / 其他号码一律返回 null（按无法验证处理）。
 */
class EvolutionNumberCheckParseTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PHONE = "8618675095407";

    private static JsonNode json(String raw) throws Exception {
        return JSON.readTree(raw);
    }

    @Test
    void 顶层数组_按number匹配_已注册() throws Exception {
        JsonNode root = json("[{\"exists\":true,\"jid\":\"8618675095407@s.whatsapp.net\",\"number\":\"8618675095407\"}]");
        assertEquals(Boolean.TRUE, EvolutionClient.parseNumberCheck(root, PHONE));
    }

    @Test
    void numbers包装_按jid匹配_未注册() throws Exception {
        JsonNode root = json("{\"numbers\":[{\"exists\":false,\"jid\":\"8618675095407:12@s.whatsapp.net\",\"number\":\"8618675095407\"}]}");
        assertEquals(Boolean.FALSE, EvolutionClient.parseNumberCheck(root, PHONE));
    }

    @Test
    void numbers包装_号码为数字类型也能匹配() throws Exception {
        JsonNode root = json("{\"numbers\":[{\"exists\":true,\"number\":8618675095407}]}");
        assertEquals(Boolean.TRUE, EvolutionClient.parseNumberCheck(root, PHONE));
    }

    @Test
    void 只匹配指定号码_其他号码的exists不采用() throws Exception {
        JsonNode root = json("[{\"exists\":false,\"number\":\"8613800000000\"},{\"exists\":true,\"number\":\"8618675095407\"}]");
        assertEquals(Boolean.TRUE, EvolutionClient.parseNumberCheck(root, PHONE));
    }

    @Test
    void 缺项或没有匹配号码_返回null() throws Exception {
        assertNull(EvolutionClient.parseNumberCheck(json("[]"), PHONE));
        assertNull(EvolutionClient.parseNumberCheck(json("{\"numbers\":[]}"), PHONE));
        assertNull(EvolutionClient.parseNumberCheck(json("[{\"exists\":true,\"number\":\"8613800000000\"}]"), PHONE));
        assertNull(EvolutionClient.parseNumberCheck(json("[{\"number\":\"8618675095407\"}]"), PHONE));
        assertNull(EvolutionClient.parseNumberCheck(json("[{\"exists\":true}]"), PHONE));
    }

    @Test
    void exists不是布尔值_返回null_不能当未注册() throws Exception {
        assertNull(EvolutionClient.parseNumberCheck(json("[{\"exists\":\"false\",\"number\":\"8618675095407\"}]"), PHONE));
        assertNull(EvolutionClient.parseNumberCheck(json("[{\"exists\":0,\"number\":\"8618675095407\"}]"), PHONE));
        assertNull(EvolutionClient.parseNumberCheck(json("[{\"exists\":null,\"number\":\"8618675095407\"}]"), PHONE));
    }

    @Test
    void 畸形响应_返回null() throws Exception {
        assertNull(EvolutionClient.parseNumberCheck(null, PHONE));
        assertNull(EvolutionClient.parseNumberCheck(json("{}"), PHONE));
        assertNull(EvolutionClient.parseNumberCheck(json("{\"numbers\":\"oops\"}"), PHONE));
        assertNull(EvolutionClient.parseNumberCheck(json("{\"status\":\"ok\"}"), PHONE));
        assertNull(EvolutionClient.parseNumberCheck(json("[null,\"x\"]"), PHONE));
        assertEquals(Boolean.TRUE, EvolutionClient.parseNumberCheck(
                json("[null,\"x\",{\"exists\":true,\"number\":\"8618675095407\"}]"), PHONE));
        assertNull(EvolutionClient.parseNumberCheck(json("[{\"exists\":true,\"number\":\"8618675095407\"}]"), ""));
        assertNull(EvolutionClient.parseNumberCheck(json("[{\"exists\":true,\"number\":\"8618675095407\"}]"), null));
    }
}
