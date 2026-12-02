/** 文件类型 */
export enum FileKind {
  /** 普通文件 */
  file = 'file',
}
/** 文件参数 */
export interface FileRequest {
  /**
   * 文件名
   * @example "report.pdf"
   */
  name: string;
  /**
   * iOS 展示方式
   * @platforms ios
   * @example "present"
   */
  presentation: string;
  /**
   * Android 新任务
   * @platforms android
   * @example false
   */
  newTask?: boolean;
  kind: FileKind;
}
export interface Envelope {
  files: FileRequest[];
  /** @platforms ios */
  appleFile?: FileRequest;
  /** @platforms android */
  robotKind?: FileKind;
}
/**
 * 文件能力
 * @shouldExport true
 * @serviceName files
 */
export interface Files {
  /**
   * 发送文件
   * @deprecated 请使用 preview
   * @example {"name":"report.pdf","presentation":"present","kind":"file"}
   */
  send(params: FileRequest): Promise<FileRequest>;
  /** @platforms android */
  preview(params: FileRequest): Promise<Envelope>;
}
/**
 * @shouldExport true
 * @serviceName files
 * @rpcKind events
 */
export interface FileEvents {
  /** 文件变更 */
  changed(): Envelope;
}
