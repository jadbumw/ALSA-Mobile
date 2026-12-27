import numpy as np

from module.base.timer import Timer
from module.logger import logger
from module.ocr.ocr import Digit
from module.storage_oil.assets import (
    OIL_STORAGE_CARD,
    OIL_STORAGE_CONFIRM,
    OIL_STORAGE_MINUS,
    OIL_STORAGE_PLUS,
    OIL_STORAGE_TAB,
    OIL_STORAGE_TAKE,
)
from module.ui.page import page_main, page_mail
from module.ui.ui import UI
from module.ui_white.assets import GOTO_MAIN_WHITE

EXTRACT_OIL = 2000
PLUS_STEP = 100
PLUS_CLICKS = EXTRACT_OIL // PLUS_STEP
STORAGE_OIL_MAX = 600000
MAX_EXTRACT_ROUNDS = 300
SUCCESS_DELAY_MINUTE = 60
FAILURE_DELAY_MINUTE = 10

# 储藏石油数字：蓝色字 (56,142,251)；区域预先避开斜杠与总量
OIL_STORAGE_OCR = Digit(
    (360, 302, 436, 330),
    letter=(56, 142, 251),
    threshold=128,
    alphabet='0123456789',
    name='OIL_STORAGE',
)
# 数量输入框（白色字）；覆盖 0 与 2000
OIL_AMOUNT_OCR = Digit(
    (370, 458, 454, 492),
    letter=(255, 255, 255),
    threshold=128,
    alphabet='0123456789',
    name='OIL_AMOUNT',
)


class StorageOil(UI):
    @staticmethod
    def _parse_threshold(value):
        try:
            threshold = int(float(str(value).strip()))
        except (TypeError, ValueError):
            logger.warning(f'Storage oil: invalid threshold {value!r}, fallback to 0')
            return 0
        return max(threshold, 0)

    @staticmethod
    def _oil_visible(image):
        crop = image[302:330, 360:436].astype(np.int16)
        mask = (
            (np.abs(crop[..., 0] - 56) <= 45)
            & (np.abs(crop[..., 1] - 142) <= 45)
            & (np.abs(crop[..., 2] - 251) <= 45)
        )
        return int(mask.sum()) >= 20

    def _read_oil(self):
        last = None
        for _ in range(16):
            self.device.screenshot()
            if not self._oil_visible(self.device.image):
                # 提取成功的 toast 会盖住数字，等待它消失
                self.device.sleep(0.35)
                continue
            try:
                value = int(OIL_STORAGE_OCR.ocr(self.device.image))
            except Exception as e:
                logger.warning(f'Storage oil: OCR error: {e}')
                value = None
            if value is not None and 0 <= value <= STORAGE_OIL_MAX:
                if value == last:
                    return value
                last = value
            self.device.sleep(0.35)
        return last if last is not None and 0 <= last <= STORAGE_OIL_MAX else None

    def _read_amount(self):
        last = None
        for _ in range(4):
            self.device.screenshot()
            try:
                value = int(OIL_AMOUNT_OCR.ocr(self.device.image))
            except Exception as e:
                logger.warning(f'Storage oil: amount OCR error: {e}')
                value = None
            if value is not None and 0 <= value <= STORAGE_OIL_MAX:
                if value == last:
                    return value
                last = value
            self.device.sleep(0.25)
        return last if last is not None and 0 <= last <= STORAGE_OIL_MAX else None

    def _open_storage(self):
        for attempt in range(1, 4):
            logger.hr(f'进入邮箱储藏室 (尝试 {attempt})', level=3)
            self.ui_ensure(page_main)
            self.device.screenshot()
            if not self.ui_main_appear_then_click(page_mail, offset=(30, 30), interval=2):
                logger.warning('Storage oil: 主界面邮箱入口未识别')
                self.device.sleep(0.5)
                continue

            mail_ready = False
            timer = Timer(5).start()
            while 1:
                self.device.screenshot()
                if self.ui_page_appear(page_mail, offset=(20, 20)):
                    mail_ready = True
                    break
                if timer.reached():
                    break
                self.device.sleep(0.3)
            if not mail_ready:
                logger.warning('Storage oil: 邮箱页面未识别')
                continue
            logger.info('Storage oil: 已进入邮箱，打开储藏室')

            self.device.click(OIL_STORAGE_TAB)
            timer = Timer(6).start()
            while 1:
                self.device.screenshot()
                if self.appear(OIL_STORAGE_CARD, threshold=15):
                    logger.info('Storage oil: 储藏室页面已打开')
                    return True
                if timer.reached():
                    break
                self.device.sleep(0.3)
            logger.warning('Storage oil: 储藏室页面未识别')
        return False

    def _reset_amount(self):
        amount = self._read_amount()
        if amount is None:
            return False
        if amount > 0:
            taps = min(amount // PLUS_STEP + 2, 60)
            logger.info(f'Storage oil: 清空数量输入 {amount}，点击减号 {taps} 次')
            self.device.multi_click(OIL_STORAGE_MINUS, taps, interval=(0.18, 0.25))
            self.device.sleep(0.6)
            amount = self._read_amount()
        logger.attr('提取数量', amount)
        return amount == 0

    def _set_amount_2000(self):
        if not self._reset_amount():
            logger.warning('Storage oil: 数量输入未归零')
            return False
        self.device.multi_click(OIL_STORAGE_PLUS, PLUS_CLICKS, interval=(0.22, 0.30))
        self.device.sleep(0.8)
        amount = self._read_amount()
        if amount is None:
            return False
        if amount != EXTRACT_OIL:
            delta = EXTRACT_OIL - amount
            if delta > 0 and delta % PLUS_STEP == 0:
                self.device.multi_click(OIL_STORAGE_PLUS, delta // PLUS_STEP, interval=(0.22, 0.30))
            elif delta < 0 and (-delta) % PLUS_STEP == 0:
                self.device.multi_click(OIL_STORAGE_MINUS, (-delta) // PLUS_STEP, interval=(0.22, 0.30))
            else:
                logger.warning(f'Storage oil: 无法把提取数量从 {amount} 调整到 {EXTRACT_OIL}')
                return False
            self.device.sleep(0.8)
            amount = self._read_amount()
        logger.attr('提取数量', amount)
        return amount == EXTRACT_OIL

    def _extract_once(self):
        if not self._set_amount_2000():
            return False
        self.device.click(OIL_STORAGE_TAKE)
        timer = Timer(6).start()
        while 1:
            self.device.screenshot()
            if self.appear(OIL_STORAGE_CONFIRM, threshold=20):
                break
            if timer.reached():
                logger.warning('Storage oil: 取出确认弹窗未识别')
                return False
            self.device.sleep(0.25)
        logger.info('Storage oil: 点击取出确认')
        self.device.click(OIL_STORAGE_CONFIRM)
        # 等待「储藏室取出成功」toast 消失，再读取新的储藏石油
        self.device.sleep(2.2)
        return True

    def _back_to_main(self):
        try:
            for _ in range(2):
                self.device.screenshot()
                if self.ui_page_appear(page_main, offset=(30, 30)):
                    logger.info('Storage oil: 已回到主界面')
                    return
                self.device.click(GOTO_MAIN_WHITE)
                self.device.sleep(1.2)
            self.device.screenshot()
            if self.ui_page_appear(page_main, offset=(30, 30)):
                logger.info('Storage oil: 已回到主界面')
                return
            logger.warning('Storage oil: 返回主界面未确认')
        except Exception as e:
            logger.warning(f'Storage oil: 返回主界面异常: {e}')

    def run(self):
        threshold = self._parse_threshold(getattr(self.config, 'StorageOil_OilThreshold', 0))
        logger.hr('储藏室石油管理', level=1)
        logger.attr('石油提取下限', threshold)
        success = False
        extracted = 0
        try:
            if not self._open_storage():
                logger.warning('Storage oil: 无法打开邮箱储藏室')
                return

            completed = False
            for round_index in range(1, MAX_EXTRACT_ROUNDS + 1):
                oil = self._read_oil()
                if oil is None:
                    logger.warning('Storage oil: 无法读取储藏石油数量')
                    break
                logger.attr('储藏室石油', oil)
                if oil < threshold:
                    logger.info(f'Storage oil: 储藏石油 {oil} 低于下限 {threshold}，不提取')
                    completed = True
                    break
                if oil < EXTRACT_OIL:
                    logger.info(f'Storage oil: 储藏石油 {oil} 不足 {EXTRACT_OIL}，不提取')
                    completed = True
                    break

                logger.hr(f'提取储藏石油 {EXTRACT_OIL}: {oil} -> {oil - EXTRACT_OIL}', level=3)
                logger.info(
                    f'Storage oil round {round_index}: storage={oil}, '
                    f'threshold={threshold}, extract={EXTRACT_OIL}'
                )
                if not self._extract_once():
                    logger.warning('Storage oil: 提取操作失败')
                    break
                after = self._read_oil()
                if after is None:
                    logger.warning('Storage oil: 提取后无法读取储藏石油数量')
                    break
                logger.attr('储藏室石油', after)
                if not (oil - EXTRACT_OIL - 100 <= after <= oil - EXTRACT_OIL + 100):
                    logger.warning(f'Storage oil: 提取后数量异常 {oil} -> {after}')
                    break
                extracted += EXTRACT_OIL
            else:
                logger.warning(f'Storage oil: 达到最大轮次 {MAX_EXTRACT_ROUNDS}')
                completed = True

            if completed:
                success = True
                logger.info(f'Storage oil: 本次共提取 {extracted} 石油')
        finally:
            self._back_to_main()
            if success:
                self.config.task_delay(minute=SUCCESS_DELAY_MINUTE)
            else:
                self.config.task_delay(minute=FAILURE_DELAY_MINUTE)