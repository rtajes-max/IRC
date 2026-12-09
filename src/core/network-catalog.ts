/**
 * Redes IRC públicas activas, con sus servidores. Es la lista que aparece en «Servidores».
 * Datos comprobados a partir de netsplit.de y de la web de cada red (ver `sources`).
 */
export interface CatalogServer {
  host: string;
  port: number;
  tls: boolean;
  /** Zona o tipo de servidor: «Aleatorio», «Europa», «EE. UU.»… */
  label: string;
}

export interface CatalogNetwork {
  name: string;
  website: string;
  /** Usuarios aproximados en el momento de preparar la lista. */
  users?: number;
  lang: string;
  notes?: string;
  sources?: string[];
  servers: CatalogServer[];
}

export const NETWORK_CATALOG: CatalogNetwork[] = [];
