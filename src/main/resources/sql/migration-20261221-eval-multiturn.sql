-- 评估用例支持多轮前置对话：同一会话中先执行 history 中的问题，再评测最终追问
ALTER TABLE `kb_eval_case`
    ADD COLUMN `history` VARCHAR(1000) NULL COMMENT '多轮用例的前置对话问题 JSON 数组' AFTER `enabled`;
