-- 评估指标拆分：忠实度只统计无依据内容，引用覆盖单独成指标
ALTER TABLE `kb_eval_run`
    ADD COLUMN `citation_coverage` DOUBLE NULL COMMENT '引用覆盖率' AFTER `faithfulness`;
