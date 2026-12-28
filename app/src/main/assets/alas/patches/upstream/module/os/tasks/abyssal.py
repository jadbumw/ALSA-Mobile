from module.config.utils import get_os_reset_remain
from module.exception import RequestHumanTakeover
from module.logger import logger
from module.os.globe_operation import OSExploreError
from module.os.map import OSMap


class OpsiAbyssal(OSMap):
    def clear_abyssal(self):
        """
        Get one abyssal logger in storage,
        attack abyssal boss,
        repair fleets in port.

        Raises:
            ActionPointLimit:
            TaskEnd: If no more abyssal loggers.
            RequestHumanTakeover: If unable to clear boss, fleets exhausted.
        """
        logger.hr('OS clear abyssal', level=1)
        self.cl1_ap_preserve()

        with self.config.temporary(STORY_ALLOW_SKIP=False):
            try:
                result = self.storage_get_next_item('ABYSSAL', use_logger=self.config.OpsiGeneral_UseLogger)
            except OSExploreError:
                # 坐标所在的海域被锁（周边海域未压制）：延后本任务，别让异常退出整个 ALAS 进程
                logger.warning('OS abyssal zone is locked, neighbouring zones may not have been explored, '
                               'delay OpsiAbyssal and let other tasks run first')
                result = False
        if not result:
            if get_os_reset_remain() == 0:
                logger.info('Just less than 1 day to OpSi reset, delay 2.5 hours')
                self.config.task_delay(minute=150, server_update=True)
            else:
                self.config.task_delay(server_update=True)
            self.config.task_stop()

        self.config.override(
            OpsiGeneral_DoRandomMapEvent=False,
            HOMO_EDGE_DETECT=False,
            STORY_OPTION=0
        )
        self.zone_init()
        result = self.run_abyssal()
        if not result:
            raise RequestHumanTakeover

        self.fleet_repair(revert=False)

    def os_abyssal(self):
        while True:
            self.clear_abyssal()
            self.config.check_task_switch()
