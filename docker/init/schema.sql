-- The same two tables for both services, one database each, so ids line up after a reset.
CREATE DATABASE quotes_legacy; CREATE DATABASE quotes_modern;
CREATE TABLE quotes_legacy.quote (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  origin CHAR(3) NOT NULL, destination CHAR(3) NOT NULL, depart_date DATE NOT NULL, adults INT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3));
CREATE TABLE quotes_legacy.quote_offer (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, quote_id BIGINT NOT NULL,
  supplier VARCHAR(16) NOT NULL, flight_no VARCHAR(8) NOT NULL, carrier VARCHAR(64) NOT NULL, cabin VARCHAR(16) NOT NULL,
  price DECIMAL(12,2) NOT NULL, currency CHAR(3) NOT NULL, baggage VARCHAR(32) NULL,
  depart_at DATETIME NOT NULL, valid_until DATETIME NOT NULL, KEY idx_quote (quote_id));
CREATE TABLE quotes_modern.quote LIKE quotes_legacy.quote;
CREATE TABLE quotes_modern.quote_offer LIKE quotes_legacy.quote_offer;
