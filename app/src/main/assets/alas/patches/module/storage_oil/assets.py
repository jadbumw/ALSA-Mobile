from module.base.button import Button

# 邮箱页面左侧「储藏室」页签
OIL_STORAGE_TAB = Button(
    area=(30, 225, 120, 265),
    color=(150, 150, 155),
    button=(30, 225, 120, 265),
    name='OIL_STORAGE_TAB',
)

# 储藏室页面标识：石油卡片白色区域左上角
OIL_STORAGE_CARD = Button(
    area=(240, 175, 300, 195),
    color=(247, 249, 255),
    button=(),
    name='OIL_STORAGE_CARD',
)

# 数量输入条上的减号 / 加号，每次 ±100
OIL_STORAGE_MINUS = Button(
    area=(240, 450, 285, 495),
    color=(57, 192, 255),
    button=(241, 451, 284, 494),
    name='OIL_STORAGE_MINUS',
)

OIL_STORAGE_PLUS = Button(
    area=(541, 450, 585, 495),
    color=(57, 192, 255),
    button=(542, 451, 584, 494),
    name='OIL_STORAGE_PLUS',
)

# 右下角「取出」按钮
OIL_STORAGE_TAKE = Button(
    area=(950, 605, 1180, 640),
    color=(173, 173, 173),
    button=(936, 597, 1198, 647),
    name='OIL_STORAGE_TAKE',
)

# 取出确认弹窗中蓝色「确定」按钮的顶部纯色条
OIL_STORAGE_CONFIRM = Button(
    area=(680, 478, 860, 488),
    color=(57, 192, 255),
    button=(700, 478, 840, 528),
    name='OIL_STORAGE_CONFIRM',
)