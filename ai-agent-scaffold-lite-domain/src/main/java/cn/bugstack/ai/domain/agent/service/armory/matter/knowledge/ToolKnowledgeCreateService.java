package cn.bugstack.ai.domain.agent.service.armory.matter.knowledge;

import cn.bugstack.ai.domain.agent.model.valobj.AiAgentConfigTableVO;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.tool.ToolCallback;

/**
 * 知识库工具构建
 *
 * @author xiaofuge bugstack.cn @小傅哥
 * 2026/5/28
 */
public interface ToolKnowledgeCreateService {

    ToolCallback[] buildToolCallback(AiAgentConfigTableVO.Module.ChatModel.ToolKnowledge toolKnowledge,
                                     OpenAiApi openAiApi) throws Exception;

}
