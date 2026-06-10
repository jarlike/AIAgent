package cn.bugstack.ai.config;

import cn.bugstack.ai.domain.agent.model.valobj.AiAgentConfigTableVO;
import cn.bugstack.ai.domain.agent.model.valobj.properties.AiAgentAutoConfigProperties;
import cn.bugstack.ai.domain.agent.service.IArmoryService;
import com.alibaba.fastjson.JSON;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Configuration;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.Map;

@Slf4j
@Configuration
@EnableConfigurationProperties(AiAgentAutoConfigProperties.class)
public class AiAgentAutoConfig implements ApplicationListener<ApplicationReadyEvent> {

    @Resource
    private AiAgentAutoConfigProperties aiAgentAutoConfigProperties;

    @Resource
    private IArmoryService armoryService;

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        try {
            if (!aiAgentAutoConfigProperties.isEnabled()) {
                log.info("Ai Agent 自动装配未启用");
                return;
            }

            Map<String, AiAgentConfigTableVO> tables = aiAgentAutoConfigProperties.getTables();
            if (null == tables || tables.isEmpty()) {
                log.warn("Ai Agent 自动装配已启用，但未读取到 ai.agent.config.tables 配置");
                return;
            }

            log.info("Ai Agent 智能体装配 {}", JSON.toJSONString(tables.values()));

            armoryService.acceptArmoryAgents(new ArrayList<>(tables.values()));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

}
