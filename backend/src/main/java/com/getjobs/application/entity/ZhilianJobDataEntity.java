package com.getjobs.application.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * zhilian_data 表实体
 */
@Data
@TableName("zhilian_data")
public class ZhilianJobDataEntity {
    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("job_id")
    private String jobId;

    @TableField("job_title")
    private String jobTitle;

    @TableField("job_link")
    private String jobLink;

    @TableField("salary")
    private String salary;

    @TableField("location")
    private String location;

    @TableField("experience")
    private String experience;

    @TableField("degree")
    private String degree;

    @TableField("company_name")
    private String companyName;

    @TableField("delivery_status")
    private String deliveryStatus; // 未投递 / 已投递 / 已过滤 / 投递失败

    /** AI 匹配分 0-100；null 表示尚未评估。 */
    @TableField("match_score")
    private Integer matchScore;

    /** AI 是否推荐投递：1=推荐，0=不推荐。 */
    @TableField("match_recommend")
    private Integer matchRecommend;

    /** AI 给出的一句匹配理由。 */
    @TableField("match_reason")
    private String matchReason;

    /** 命中的关键词，顿号分隔。 */
    @TableField("match_keywords")
    private String matchKeywords;

    /** 缺失的关键词，顿号分隔。 */
    @TableField("match_missing")
    private String matchMissing;

    /** 最近一次打分时间，用于复用缓存。 */
    @TableField("match_at")
    private LocalDateTime matchAt;

    @TableField("create_time")
    private LocalDateTime createTime;

    @TableField("update_time")
    private LocalDateTime updateTime;
}