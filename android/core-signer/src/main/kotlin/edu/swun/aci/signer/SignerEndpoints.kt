package edu.swun.aci.signer

/** 签到流程固定 API 端点。 */
internal object SignerEndpoints {
    const val USER_INFO: String = "/jwmobile/biz/user/info"
    const val SCHOOL_TIME: String = "schedule/school/time"
    const val QUERY_SCHEDULE: String = "schedule/querySchedule"
    const val QUERY_COURSE_INFO: String = "schedule/queryCourseInfo"

    /** 单个教学班详情：带回 `teacherInfo[].xm`（教师姓名）的端点。 */
    const val QUERY_SCHEDULE_DETAIL: String = "schedule/queryScheduleDetail"
    const val CURRENT_LESSON: String = "lesson/queryCurrentLesson"
    const val SIGNIN_DETAIL: String = "signin/detail"
    const val QUERY_SIGNIN_DETAIL: String = "signin/querySigninDetail"
    const val CHECK_ALLOW_SIGN: String = "signin/checkAllowSign"
    const val SIGN: String = "signin/sign"
}
