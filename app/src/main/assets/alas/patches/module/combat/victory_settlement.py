from module.base.button import Button

# 战斗胜利结算页（游戏设置「展示结算角色=开」的带立绘布局）右下角橙色「确定」。
# 该布局下原版 BATTLE_STATUS_* 的评级区域与点击坐标都不成立，单独用模板兜住：
# 识别到就点右下角确定继续结算，而不是走未知页右上角主页兜底。
BATTLE_VICTORY_CONFIRM = Button(
    area=(1100, 640, 1264, 694),
    color=(),
    button=(1090, 632, 1276, 702),
    file='./assets/cn/ui/BATTLE_VICTORY_CONFIRM.png',
    name='BATTLE_VICTORY_CONFIRM',
)